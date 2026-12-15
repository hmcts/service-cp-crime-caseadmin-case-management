package uk.gov.hmcts.cp.acl;

import static uk.gov.hmcts.cp.acl.ExpectedPermission.builder;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Permissions used by the access control rules in {@code acl/casemanagement-rules.drl}.
 */
public final class RuleConstants {

    private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder().build();

    private RuleConstants() {
        throw new IllegalAccessError("Utility class");
    }

    /** Access to bulk case management: search, view, remove a case and move cases (CAD-2061). */
    public static String getBulkCaseManagementPermission() {
        final ExpectedPermission expectedPermission = builder()
                .withObject("BULK_CASE_MANAGEMENT")
                .withAction("GrantAccess")
                .build();
        return OBJECT_MAPPER.writeValueAsString(expectedPermission);
    }
}
