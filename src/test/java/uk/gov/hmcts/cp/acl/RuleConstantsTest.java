package uk.gov.hmcts.cp.acl;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import uk.gov.moj.cpp.authz.http.dto.UserPermission;

class RuleConstantsTest {

    @Test
    void bulk_case_management_permission_is_the_object_and_action_as_json() {
        assertThat(RuleConstants.getBulkCaseManagementPermission())
                .isEqualTo("{\"object\":\"BULK_CASE_MANAGEMENT\",\"action\":\"GrantAccess\"}");
    }

    @Test
    void bulk_case_management_permission_reads_as_the_auth_library_permission() throws Exception {
        final UserPermission permission = new ObjectMapper()
                .readValue(RuleConstants.getBulkCaseManagementPermission(), UserPermission.class);

        assertThat(permission.object()).isEqualTo("BULK_CASE_MANAGEMENT");
        assertThat(permission.action()).isEqualTo("GrantAccess");
    }
}
