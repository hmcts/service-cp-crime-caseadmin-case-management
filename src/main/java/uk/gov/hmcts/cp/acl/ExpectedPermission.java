package uk.gov.hmcts.cp.acl;

/**
 * A permission a rule expects the user to have, written as JSON for
 * {@code UserAndGroupProvider.hasPermission}.
 */
public record ExpectedPermission(String object, String action) {

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String object;
        private String action;

        private Builder() {
        }

        public Builder withObject(final String object) {
            this.object = object;
            return this;
        }

        public Builder withAction(final String action) {
            this.action = action;
            return this;
        }

        public ExpectedPermission build() {
            return new ExpectedPermission(object, action);
        }
    }
}
