package uk.gov.hmcts.cp.services;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import uk.gov.hmcts.cp.clients.ProgressionClient;
import uk.gov.hmcts.cp.entity.GroupCaseEntity;
import uk.gov.hmcts.cp.entity.RemovedCaseEntity;
import uk.gov.hmcts.cp.entity.ResultingIntent;
import uk.gov.hmcts.cp.exceptions.GroupCaseNotFoundException;
import uk.gov.hmcts.cp.openapi.model.ExtractCasesRequest;
import uk.gov.hmcts.cp.openapi.model.LeadCase;
import uk.gov.hmcts.cp.repository.GroupCaseRepository;
import uk.gov.hmcts.cp.repository.RemovedCaseRepository;

/**
 * Extracts cases from a group. With newGroup=false (CAD-1860) one case is removed as an individual
 * case and recorded in removed_case (CAD-1859). With newGroup=true (CAD-1862) one or more cases are
 * moved into a new group, whose id is generated here and whose lead is chosen by the caller
 * (newGroupLeadCase); the new group copies the original group's hearing details and records it as
 * its parent. Commands are sent to Progression as the calling user (their CJSCPPUID), so Progression's
 * events carry that user and the caller's user-based notification subscription receives them.
 * Checks use case management's own group_case row; Progression is not queried, so case
 * membership is validated by Progression after it accepts the command. The groups are changed only
 * after Progression accepts the command with 202. If Progression later fails to process it, the
 * stored case count no longer matches Progression and the group case view shows the count-mismatch
 * warning.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class GroupCaseExtractService {

    // a case can only be removed from a group that has at least 2 cases, so at least 1 remains
    private static final int MIN_CASES_BEFORE_REMOVAL = 2;

    // a move must leave at least this many cases in the original group
    private static final int MIN_CASES_LEFT_AFTER_MOVE = 1;

    // CAD-1860 removes one case per request
    private static final int MAX_CASES_PER_REMOVAL = 1;

    private final GroupCaseRepository groupCaseRepository;
    private final RemovedCaseRepository removedCaseRepository;
    private final ProgressionClient progressionClient;

    /**
     * Removes the case in the request as an individual case (newGroup=false), or moves the cases
     * in the request into a new group (newGroup=true). The Progression command is sent as the caller.
     *
     * @param cjsCppUid the calling user, sent to Progression as CJSCPPUID
     * @param groupId the group the cases are extracted from
     * @param request the cases to extract and the lead cases chosen by the caller
     * @return the id of the new group when cases were moved to a new group, otherwise empty
     * @throws ResponseStatusException with 400 if the request breaks a rule
     * @throws GroupCaseNotFoundException if the group does not exist
     * @throws uk.gov.hmcts.cp.exceptions.ProgressionCommandRejectedException if Progression does not reply 202
     */
    @Transactional
    public Optional<UUID> extractCases(final String cjsCppUid, final UUID groupId, final ExtractCasesRequest request) {
        Optional<UUID> newGroupId = Optional.empty();
        if (Boolean.TRUE.equals(request.getNewGroup())) {
            newGroupId = Optional.of(moveToNewGroup(cjsCppUid, groupId, request));
        } else {
            removeIndividualCase(cjsCppUid, groupId, request);
        }
        return newGroupId;
    }

    /** Removes one case as an individual case. resultingIntent is ignored. */
    private void removeIndividualCase(final String cjsCppUid, final UUID groupId, final ExtractCasesRequest request) {
        if (request.getNewGroupLeadCase() != null) {
            throw badRequest("newGroupLeadCase must not be supplied when newGroup is false");
        }
        if (request.getCaseIds().size() > MAX_CASES_PER_REMOVAL) {
            throw badRequest("Only one case can be removed at a time");
        }
        final UUID caseId = request.getCaseIds().getFirst();

        final GroupCaseEntity group = lockGroup(groupId);
        // checked after the group row is locked, so two requests removing the same case run in turn
        if (removedCaseRepository.existsById(caseId)) {
            throw badRequest("The case has already been removed from a group");
        }
        if (group.getCaseCount() < MIN_CASES_BEFORE_REMOVAL) {
            throw badRequest("The group must have at least 2 cases to remove one");
        }

        final boolean leadRemoved = caseId.equals(group.getLeadCaseId());
        final LeadCase newLead = validatedNewLead(request.getLeadCase(), leadRemoved, List.of(caseId), "removed");

        progressionClient.removeCaseFromGroup(cjsCppUid, caseId, groupId,
                leadRemoved ? newLead.getLeadCaseId() : null);

        group.setCaseCount(group.getCaseCount() - 1);
        if (leadRemoved) {
            setLead(group, newLead);
        }
        groupCaseRepository.saveAndFlush(group);
        removedCaseRepository.saveAndFlush(RemovedCaseEntity.builder()
                .caseId(caseId)
                .groupId(groupId)
                .build());
        log.info("Case removed from group {}: Progression accepted the command, lead changed: {}, case count now {}",
                groupId, leadRemoved, group.getCaseCount());
    }

    /** Moves the cases into a new group and returns the new group's id. */
    private UUID moveToNewGroup(final String cjsCppUid, final UUID groupId, final ExtractCasesRequest request) {
        final List<UUID> caseIds = request.getCaseIds();
        if (new HashSet<>(caseIds).size() != caseIds.size()) {
            throw badRequest("caseIds must not contain the same case more than once");
        }
        final LeadCase newGroupLead = request.getNewGroupLeadCase();
        if (newGroupLead == null) {
            throw badRequest("newGroupLeadCase is required when newGroup is true");
        }
        if (!caseIds.contains(newGroupLead.getLeadCaseId())) {
            throw badRequest("newGroupLeadCase must be one of the cases being moved");
        }

        final GroupCaseEntity group = lockGroup(groupId);
        // checked after the group row is locked, so two requests moving the same case run in turn
        if (caseIds.stream().anyMatch(removedCaseRepository::existsById)) {
            throw badRequest("A case has already been removed from a group");
        }
        final int casesLeft = group.getCaseCount() - caseIds.size();
        if (casesLeft < MIN_CASES_LEFT_AFTER_MOVE) {
            throw badRequest("At least one case must stay in the group");
        }

        final boolean leadMoved = caseIds.contains(group.getLeadCaseId());
        final LeadCase newLead = validatedNewLead(request.getLeadCase(), leadMoved, caseIds, "moved");
        final UUID newGroupId = UUID.randomUUID();

        progressionClient.moveGroupCases(cjsCppUid, groupId,
                leadMoved ? newLead.getLeadCaseId() : null, newGroupId, caseIds, newGroupLead.getLeadCaseId());

        group.setCaseCount(casesLeft);
        if (leadMoved) {
            setLead(group, newLead);
        }
        groupCaseRepository.saveAndFlush(group);
        groupCaseRepository.saveAndFlush(newGroup(group, newGroupId, request, newGroupLead));
        log.info("{} case(s) moved from group {} to new group {}: Progression accepted the command, "
                        + "lead changed: {}, case count now {}",
                caseIds.size(), groupId, newGroupId, leadMoved, casesLeft);
        return newGroupId;
    }

    /**
     * Checks leadCase, the original group's new lead: required only when its current lead leaves,
     * and it must be a case that stays in the group.
     */
    private static LeadCase validatedNewLead(final LeadCase newLead, final boolean leadLeaves,
            final List<UUID> leavingCaseIds, final String action) {
        if (leadLeaves && newLead == null) {
            throw badRequest("leadCase is required when the lead case is " + action);
        }
        if (!leadLeaves && newLead != null) {
            throw badRequest("leadCase must not be supplied when the lead case is not " + action);
        }
        if (newLead != null && leavingCaseIds.contains(newLead.getLeadCaseId())) {
            throw badRequest("leadCase must be a case that stays in the group");
        }
        return newLead;
    }

    private GroupCaseEntity lockGroup(final UUID groupId) {
        return groupCaseRepository.findWithLockByGroupId(groupId)
                .orElseThrow(() -> new GroupCaseNotFoundException(groupId));
    }

    private static void setLead(final GroupCaseEntity group, final LeadCase lead) {
        group.setLeadCaseId(lead.getLeadCaseId());
        group.setLeadCaseUrn(lead.getCaseUrn());
        group.setLeadDefendantName(lead.getDefendantName());
    }

    /** The new group: the parent's hearing details, the moved cases' count, the chosen lead and intent. */
    private static GroupCaseEntity newGroup(final GroupCaseEntity parent, final UUID newGroupId,
            final ExtractCasesRequest request, final LeadCase lead) {
        final GroupCaseEntity newGroup = GroupCaseEntity.builder()
                .groupId(newGroupId)
                .parentGroupId(parent.getGroupId())
                .dateOfHearing(parent.getDateOfHearing())
                .courtHearingLocation(parent.getCourtHearingLocation())
                .courtCentreId(parent.getCourtCentreId())
                .courtroomId(parent.getCourtroomId())
                .prosecutingAuthorityCode(parent.getProsecutingAuthorityCode())
                .prosecutingAuthorityName(parent.getProsecutingAuthorityName())
                .offenceType(parent.getOffenceType())
                .caseCount(request.getCaseIds().size())
                .resultingIntent(ResultingIntent.valueOf(request.getResultingIntent().name()))
                .build();
        setLead(newGroup, lead);
        return newGroup;
    }

    private static ResponseStatusException badRequest(final String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
