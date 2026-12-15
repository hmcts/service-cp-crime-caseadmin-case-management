package uk.gov.hmcts.cp.acl;

/**
 * Permissions used by the access control rules in {@code acl/casemanagement-rules.drl}.
 */
public final class RuleConstants {

    /** Access to bulk case management: search, view, remove a case and move cases (CAD-2061). */
    public static final String BULK_CASE_MANAGEMENT_PERMISSION =
            "{\"object\":\"BULK_CASE_MANAGEMENT\",\"action\":\"GrantAccess\"}";

    private RuleConstants() {
    }
}
