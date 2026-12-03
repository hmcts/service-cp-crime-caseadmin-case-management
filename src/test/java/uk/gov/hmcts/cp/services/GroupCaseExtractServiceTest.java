package uk.gov.hmcts.cp.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.server.ResponseStatusException;
import uk.gov.hmcts.cp.clients.ProgressionClient;
import uk.gov.hmcts.cp.config.CaseManagementSystemUser;
import uk.gov.hmcts.cp.entity.GroupCaseEntity;
import uk.gov.hmcts.cp.entity.RemovedCaseEntity;
import uk.gov.hmcts.cp.exceptions.GroupCaseNotFoundException;
import uk.gov.hmcts.cp.exceptions.ProgressionCommandRejectedException;
import uk.gov.hmcts.cp.exceptions.SystemUserNotConfiguredException;
import uk.gov.hmcts.cp.openapi.model.ExtractCasesRequest;
import uk.gov.hmcts.cp.openapi.model.LeadCase;
import uk.gov.hmcts.cp.openapi.model.ResultingIntent;
import uk.gov.hmcts.cp.repository.GroupCaseRepository;
import uk.gov.hmcts.cp.repository.RemovedCaseRepository;

@ExtendWith(MockitoExtension.class)
class GroupCaseExtractServiceTest {

    private static final UUID GROUP_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID LEAD_CASE_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID MEMBER_CASE_ID = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final UUID NEW_LEAD_CASE_ID = UUID.fromString("00000000-0000-0000-0000-000000000004");
    private static final UUID SECOND_MEMBER_ID = UUID.fromString("00000000-0000-0000-0000-000000000005");
    private static final String SYSTEM_USER_ID = "00000000-0000-0000-0000-0000000000aa";

    @Mock
    private GroupCaseRepository groupCaseRepository;

    @Mock
    private RemovedCaseRepository removedCaseRepository;

    @Mock
    private ProgressionClient progressionClient;

    @Mock
    private CaseManagementSystemUser systemUser;

    private GroupCaseExtractService service;

    @BeforeEach
    void setUp() {
        service = new GroupCaseExtractService(groupCaseRepository, removedCaseRepository, progressionClient, systemUser);
    }

    private static GroupCaseEntity storedGroupCase(final int caseCount) {
        return GroupCaseEntity.builder()
                .groupId(GROUP_ID)
                .leadCaseId(LEAD_CASE_ID)
                .leadCaseUrn("TESTURN0001")
                .leadDefendantName("Example Defendant")
                .dateOfHearing(LocalDate.of(2026, 12, 1))
                .courtHearingLocation("B01LY01")
                .courtCentreId(UUID.randomUUID())
                .prosecutingAuthorityCode("EXAMPLE01")
                .offenceType("Council Tax")
                .caseCount(caseCount)
                .build();
    }

    private static ExtractCasesRequest.ExtractCasesRequestBuilder removeOne(final UUID caseId) {
        return ExtractCasesRequest.builder()
                .caseIds(List.of(caseId))
                .newGroup(false)
                .resultingIntent(ResultingIntent.GRANT);
    }

    private static LeadCase lead(final UUID caseId) {
        return LeadCase.builder()
                .leadCaseId(caseId)
                .caseUrn("URN-" + caseId.toString().substring(30))
                .defendantName("Defendant " + caseId.toString().substring(30))
                .build();
    }

    private static ExtractCasesRequest.ExtractCasesRequestBuilder move(final UUID... caseIds) {
        return ExtractCasesRequest.builder()
                .caseIds(List.of(caseIds))
                .newGroup(true)
                .newGroupLeadCase(lead(caseIds[0]))
                .resultingIntent(ResultingIntent.ADJOURN);
    }

    private List<GroupCaseEntity> savedGroups() {
        final ArgumentCaptor<GroupCaseEntity> captor = ArgumentCaptor.forClass(GroupCaseEntity.class);
        verify(groupCaseRepository, times(2)).saveAndFlush(captor.capture());
        return captor.getAllValues();
    }

    private static LeadCase newLead() {
        return LeadCase.builder()
                .leadCaseId(NEW_LEAD_CASE_ID)
                .caseUrn("TESTURN0004")
                .defendantName("Another Defendant")
                .build();
    }

    private GroupCaseEntity givenStoredGroup(final int caseCount) {
        final GroupCaseEntity entity = storedGroupCase(caseCount);
        when(groupCaseRepository.findWithLockByGroupId(GROUP_ID)).thenReturn(Optional.of(entity));
        return entity;
    }

    private void assertBadRequest(final ExtractCasesRequest request, final String messagePart) {
        assertThatThrownBy(() -> service.extractCases(GROUP_ID, request))
                .isInstanceOfSatisfying(ResponseStatusException.class, exception -> {
                    assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(exception.getReason()).contains(messagePart);
                });
        verifyNoInteractions(progressionClient);
        verify(groupCaseRepository, never()).saveAndFlush(any());
        verify(removedCaseRepository, never()).saveAndFlush(any());
    }

    private RemovedCaseEntity savedRemovedCase() {
        final ArgumentCaptor<RemovedCaseEntity> captor = ArgumentCaptor.forClass(RemovedCaseEntity.class);
        verify(removedCaseRepository).saveAndFlush(captor.capture());
        return captor.getValue();
    }

    @Test
    void removing_a_member_case_should_send_the_remove_command_and_reduce_the_case_count() {
        final GroupCaseEntity entity = givenStoredGroup(5);
        when(systemUser.getSystemUserId()).thenReturn(SYSTEM_USER_ID);

        service.extractCases(GROUP_ID, removeOne(MEMBER_CASE_ID).build());

        verify(progressionClient).removeCaseFromGroup(SYSTEM_USER_ID, MEMBER_CASE_ID, GROUP_ID, null);
        verify(groupCaseRepository).saveAndFlush(entity);
        assertThat(entity.getCaseCount()).isEqualTo(4);
        assertThat(entity.getLeadCaseId()).isEqualTo(LEAD_CASE_ID);
        assertThat(entity.getLeadCaseUrn()).isEqualTo("TESTURN0001");
        assertThat(entity.getLeadDefendantName()).isEqualTo("Example Defendant");
        final RemovedCaseEntity removed = savedRemovedCase();
        assertThat(removed.getCaseId()).isEqualTo(MEMBER_CASE_ID);
        assertThat(removed.getGroupId()).isEqualTo(GROUP_ID);
    }

    @Test
    void removing_the_lead_case_should_send_the_new_lead_and_store_it_as_the_group_lead() {
        final GroupCaseEntity entity = givenStoredGroup(3);
        when(systemUser.getSystemUserId()).thenReturn(SYSTEM_USER_ID);

        service.extractCases(GROUP_ID, removeOne(LEAD_CASE_ID).leadCase(newLead()).build());

        verify(progressionClient).removeCaseFromGroup(SYSTEM_USER_ID, LEAD_CASE_ID, GROUP_ID, NEW_LEAD_CASE_ID);
        verify(groupCaseRepository).saveAndFlush(entity);
        assertThat(entity.getCaseCount()).isEqualTo(2);
        assertThat(entity.getLeadCaseId()).isEqualTo(NEW_LEAD_CASE_ID);
        assertThat(entity.getLeadCaseUrn()).isEqualTo("TESTURN0004");
        assertThat(entity.getLeadDefendantName()).isEqualTo("Another Defendant");
        assertThat(savedRemovedCase().getCaseId()).isEqualTo(LEAD_CASE_ID);
    }

    @Test
    void case_already_removed_should_be_rejected() {
        givenStoredGroup(5);
        when(removedCaseRepository.existsById(MEMBER_CASE_ID)).thenReturn(true);

        assertBadRequest(removeOne(MEMBER_CASE_ID).build(), "already been removed");
    }

    @Test
    void resulting_intent_should_be_ignored() {
        final GroupCaseEntity entity = givenStoredGroup(4);
        when(systemUser.getSystemUserId()).thenReturn(SYSTEM_USER_ID);

        service.extractCases(GROUP_ID, removeOne(MEMBER_CASE_ID).resultingIntent(ResultingIntent.WITHDRAW).build());

        assertThat(entity.getResultingIntent()).isEqualTo(uk.gov.hmcts.cp.entity.ResultingIntent.GRANT);
        assertThat(entity.getCaseCount()).isEqualTo(3);
    }

    @Test
    void removal_should_not_return_a_new_group_id() {
        givenStoredGroup(5);
        when(systemUser.getSystemUserId()).thenReturn(SYSTEM_USER_ID);

        assertThat(service.extractCases(GROUP_ID, removeOne(MEMBER_CASE_ID).build())).isEmpty();
    }

    @Test
    void new_group_lead_case_on_a_removal_should_be_rejected() {
        assertBadRequest(removeOne(MEMBER_CASE_ID).newGroupLeadCase(lead(MEMBER_CASE_ID)).build(),
                "newGroupLeadCase must not be supplied");
        verify(groupCaseRepository, never()).findWithLockByGroupId(any());
    }

    @Test
    void more_than_one_case_should_be_rejected() {
        assertBadRequest(removeOne(MEMBER_CASE_ID).caseIds(List.of(MEMBER_CASE_ID, NEW_LEAD_CASE_ID)).build(),
                "one case");
        verify(groupCaseRepository, never()).findWithLockByGroupId(any());
    }

    @Test
    void unknown_group_should_throw_not_found() {
        when(groupCaseRepository.findWithLockByGroupId(GROUP_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.extractCases(GROUP_ID, removeOne(MEMBER_CASE_ID).build()))
                .isInstanceOf(GroupCaseNotFoundException.class);
        verifyNoInteractions(progressionClient);
    }

    @Test
    void group_with_fewer_than_two_cases_should_be_rejected() {
        givenStoredGroup(1);

        assertBadRequest(removeOne(MEMBER_CASE_ID).build(), "at least 2 cases");
    }

    @Test
    void group_with_two_cases_should_allow_a_removal_leaving_one() {
        final GroupCaseEntity entity = givenStoredGroup(2);
        when(systemUser.getSystemUserId()).thenReturn(SYSTEM_USER_ID);

        service.extractCases(GROUP_ID, removeOne(MEMBER_CASE_ID).build());

        verify(groupCaseRepository).saveAndFlush(entity);
        assertThat(entity.getCaseCount()).isEqualTo(1);
    }

    @Test
    void removing_the_lead_without_a_new_lead_should_be_rejected() {
        givenStoredGroup(5);

        assertBadRequest(removeOne(LEAD_CASE_ID).build(), "leadCase is required");
    }

    @Test
    void new_lead_when_the_lead_is_not_removed_should_be_rejected() {
        givenStoredGroup(5);

        assertBadRequest(removeOne(MEMBER_CASE_ID).leadCase(newLead()).build(), "leadCase must not be supplied");
    }

    @Test
    void new_lead_that_is_the_removed_case_should_be_rejected() {
        givenStoredGroup(5);
        final LeadCase sameAsRemoved = LeadCase.builder()
                .leadCaseId(LEAD_CASE_ID).caseUrn("TESTURN0001").defendantName("Example Defendant").build();

        assertBadRequest(removeOne(LEAD_CASE_ID).leadCase(sameAsRemoved).build(), "stays in the group");
    }

    @Test
    void missing_system_user_should_fail_without_calling_progression_or_saving() {
        givenStoredGroup(5);
        when(systemUser.getSystemUserId()).thenThrow(new SystemUserNotConfiguredException());

        assertThatThrownBy(() -> service.extractCases(GROUP_ID, removeOne(MEMBER_CASE_ID).build()))
                .isInstanceOf(SystemUserNotConfiguredException.class);
        verifyNoInteractions(progressionClient);
        verify(groupCaseRepository, never()).saveAndFlush(any());
        verify(removedCaseRepository, never()).saveAndFlush(any());
    }

    @Test
    void progression_not_accepting_the_command_should_leave_the_group_unchanged() {
        final GroupCaseEntity entity = givenStoredGroup(5);
        when(systemUser.getSystemUserId()).thenReturn(SYSTEM_USER_ID);
        doThrow(new ProgressionCommandRejectedException(HttpStatusCode.valueOf(403)))
                .when(progressionClient).removeCaseFromGroup(eq(SYSTEM_USER_ID), eq(MEMBER_CASE_ID), eq(GROUP_ID), isNull());

        assertThatThrownBy(() -> service.extractCases(GROUP_ID, removeOne(MEMBER_CASE_ID).build()))
                .isInstanceOf(ProgressionCommandRejectedException.class);
        verify(groupCaseRepository, never()).saveAndFlush(any());
        verify(removedCaseRepository, never()).saveAndFlush(any());
        assertThat(entity.getCaseCount()).isEqualTo(5);
        assertThat(entity.getLeadCaseId()).isEqualTo(LEAD_CASE_ID);
    }

    // ---- CAD-1862: move cases to a new group (newGroup=true) ----

    @Test
    void moving_cases_without_the_lead_should_send_the_move_command_and_create_the_new_group() {
        final GroupCaseEntity original = givenStoredGroup(5);
        original.setCourtroomId(UUID.randomUUID());
        original.setProsecutingAuthorityName("Example Council");
        when(systemUser.getSystemUserId()).thenReturn(SYSTEM_USER_ID);

        final Optional<UUID> newGroupId = service.extractCases(GROUP_ID,
                move(MEMBER_CASE_ID, SECOND_MEMBER_ID).newGroupLeadCase(lead(SECOND_MEMBER_ID)).build());

        assertThat(newGroupId).isPresent();
        verify(progressionClient).moveGroupCases(SYSTEM_USER_ID, GROUP_ID, null, newGroupId.get(),
                List.of(MEMBER_CASE_ID, SECOND_MEMBER_ID), SECOND_MEMBER_ID);
        final List<GroupCaseEntity> saved = savedGroups();
        assertThat(saved.get(0)).isSameAs(original);
        assertThat(original.getCaseCount()).isEqualTo(3);
        assertThat(original.getLeadCaseId()).isEqualTo(LEAD_CASE_ID);
        assertThat(original.getResultingIntent()).isEqualTo(uk.gov.hmcts.cp.entity.ResultingIntent.GRANT);

        final GroupCaseEntity created = saved.get(1);
        assertThat(created.getGroupId()).isEqualTo(newGroupId.get());
        assertThat(created.getParentGroupId()).isEqualTo(GROUP_ID);
        assertThat(created.getCaseCount()).isEqualTo(2);
        assertThat(created.getLeadCaseId()).isEqualTo(SECOND_MEMBER_ID);
        assertThat(created.getLeadCaseUrn()).isEqualTo(lead(SECOND_MEMBER_ID).getCaseUrn());
        assertThat(created.getLeadDefendantName()).isEqualTo(lead(SECOND_MEMBER_ID).getDefendantName());
        assertThat(created.getResultingIntent()).isEqualTo(uk.gov.hmcts.cp.entity.ResultingIntent.ADJOURN);
        assertThat(created.getDateOfHearing()).isEqualTo(original.getDateOfHearing());
        assertThat(created.getCourtHearingLocation()).isEqualTo(original.getCourtHearingLocation());
        assertThat(created.getCourtCentreId()).isEqualTo(original.getCourtCentreId());
        assertThat(created.getCourtroomId()).isEqualTo(original.getCourtroomId());
        assertThat(created.getProsecutingAuthorityCode()).isEqualTo(original.getProsecutingAuthorityCode());
        assertThat(created.getProsecutingAuthorityName()).isEqualTo("Example Council");
        assertThat(created.getOffenceType()).isEqualTo(original.getOffenceType());
        verify(removedCaseRepository, never()).saveAndFlush(any());
    }

    @Test
    void moving_the_lead_should_send_and_store_the_original_group_new_lead() {
        final GroupCaseEntity original = givenStoredGroup(5);
        when(systemUser.getSystemUserId()).thenReturn(SYSTEM_USER_ID);

        final Optional<UUID> newGroupId = service.extractCases(GROUP_ID,
                move(LEAD_CASE_ID, MEMBER_CASE_ID).leadCase(newLead()).build());

        verify(progressionClient).moveGroupCases(SYSTEM_USER_ID, GROUP_ID, NEW_LEAD_CASE_ID, newGroupId.orElseThrow(),
                List.of(LEAD_CASE_ID, MEMBER_CASE_ID), LEAD_CASE_ID);
        final List<GroupCaseEntity> saved = savedGroups();
        assertThat(original.getCaseCount()).isEqualTo(3);
        assertThat(original.getLeadCaseId()).isEqualTo(NEW_LEAD_CASE_ID);
        assertThat(original.getLeadCaseUrn()).isEqualTo("TESTURN0004");
        assertThat(original.getLeadDefendantName()).isEqualTo("Another Defendant");
        assertThat(saved.get(1).getLeadCaseId()).isEqualTo(LEAD_CASE_ID);
    }

    @Test
    void move_leaving_one_case_should_be_allowed() {
        final GroupCaseEntity original = givenStoredGroup(3);
        when(systemUser.getSystemUserId()).thenReturn(SYSTEM_USER_ID);

        service.extractCases(GROUP_ID, move(MEMBER_CASE_ID, SECOND_MEMBER_ID).build());

        assertThat(original.getCaseCount()).isEqualTo(1);
    }

    @Test
    void move_leaving_no_cases_should_be_rejected() {
        givenStoredGroup(2);

        assertBadRequest(move(MEMBER_CASE_ID, SECOND_MEMBER_ID).build(), "At least one case must stay");
    }

    @Test
    void move_without_a_new_group_lead_should_be_rejected() {
        assertBadRequest(move(MEMBER_CASE_ID).newGroupLeadCase(null).build(), "newGroupLeadCase is required");
        verify(groupCaseRepository, never()).findWithLockByGroupId(any());
    }

    @Test
    void new_group_lead_that_is_not_moved_should_be_rejected() {
        assertBadRequest(move(MEMBER_CASE_ID).newGroupLeadCase(lead(SECOND_MEMBER_ID)).build(),
                "newGroupLeadCase must be one of the cases being moved");
    }

    @Test
    void duplicate_case_ids_should_be_rejected() {
        assertBadRequest(move(MEMBER_CASE_ID, MEMBER_CASE_ID).build(), "more than once");
    }

    @Test
    void moving_the_lead_without_a_new_lead_should_be_rejected() {
        givenStoredGroup(5);

        assertBadRequest(move(LEAD_CASE_ID, MEMBER_CASE_ID).build(), "leadCase is required when the lead case is moved");
    }

    @Test
    void new_lead_when_the_lead_is_not_moved_should_be_rejected() {
        givenStoredGroup(5);

        assertBadRequest(move(MEMBER_CASE_ID).leadCase(newLead()).build(), "leadCase must not be supplied");
    }

    @Test
    void new_lead_that_is_also_moved_should_be_rejected() {
        givenStoredGroup(5);

        assertBadRequest(move(LEAD_CASE_ID, NEW_LEAD_CASE_ID).leadCase(newLead()).build(), "stays in the group");
    }

    @Test
    void moving_a_case_already_removed_should_be_rejected() {
        givenStoredGroup(5);
        when(removedCaseRepository.existsById(any())).thenAnswer(call -> SECOND_MEMBER_ID.equals(call.getArgument(0)));

        assertBadRequest(move(MEMBER_CASE_ID, SECOND_MEMBER_ID).build(), "already been removed");
    }

    @Test
    void unknown_group_on_a_move_should_throw_not_found() {
        when(groupCaseRepository.findWithLockByGroupId(GROUP_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.extractCases(GROUP_ID, move(MEMBER_CASE_ID).build()))
                .isInstanceOf(GroupCaseNotFoundException.class);
        verifyNoInteractions(progressionClient);
    }

    @Test
    void progression_not_accepting_the_move_should_leave_both_groups_unsaved() {
        final GroupCaseEntity original = givenStoredGroup(5);
        when(systemUser.getSystemUserId()).thenReturn(SYSTEM_USER_ID);
        doThrow(new ProgressionCommandRejectedException(HttpStatusCode.valueOf(500)))
                .when(progressionClient).moveGroupCases(eq(SYSTEM_USER_ID), eq(GROUP_ID), isNull(), any(),
                        eq(List.of(MEMBER_CASE_ID)), eq(MEMBER_CASE_ID));

        assertThatThrownBy(() -> service.extractCases(GROUP_ID, move(MEMBER_CASE_ID).build()))
                .isInstanceOf(ProgressionCommandRejectedException.class);
        verify(groupCaseRepository, never()).saveAndFlush(any());
        assertThat(original.getCaseCount()).isEqualTo(5);
    }
}
