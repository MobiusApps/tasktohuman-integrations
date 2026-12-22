package com.tasktohuman;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;

/**
 * A task to create. Build one with {@link #builder(String)}; only the task type is required. Whatever is not set is
 * left out of the request.
 */
public final class CreateTaskRequest {
    final String taskType;
    final String title;
    final JsonNode payload;
    final String callbackUrl;
    final Integer deadlineMinutes;
    final String owner;
    final List<Approver> approvers;
    final List<ChainStep> chain;
    final String urgency;
    /** Each one a String (the id of an uploaded file) or a FileUpload. */
    final List<Object> files;

    private CreateTaskRequest(Builder builder) {
        taskType = builder.taskType;
        title = builder.title;
        payload = builder.payload;
        callbackUrl = builder.callbackUrl;
        deadlineMinutes = builder.deadlineMinutes;
        owner = builder.owner;
        approvers = List.copyOf(builder.approvers);
        chain = List.copyOf(builder.chain);
        urgency = builder.urgency;
        files = List.copyOf(builder.files);
    }

    /**
     * Starts a request.
     *
     * @param taskType the task type's key, such as {@code approve_refund}
     * @return a builder
     */
    public static Builder builder(String taskType) {
        return new Builder(taskType);
    }

    /** Builds a {@link CreateTaskRequest}. */
    public static final class Builder {
        private final String taskType;
        private String title;
        private JsonNode payload;
        private String callbackUrl;
        private Integer deadlineMinutes;
        private String owner;
        private List<Approver> approvers = List.of();
        private List<ChainStep> chain = List.of();
        private String urgency;
        private final List<Object> files = new ArrayList<>();

        private Builder(String taskType) {
            if (taskType == null) {
                throw new IllegalArgumentException("CreateTaskRequest: taskType is required.");
            }
            this.taskType = taskType;
        }

        /**
         * The title.
         *
         * @param title up to 200 characters; shown in notifications, so keep sensitive data out of it
         * @return this builder
         */
        public Builder title(String title) {
            this.title = title;
            return this;
        }

        /**
         * The task type's fields, up to 64 KB.
         *
         * @param payload a {@code Map}, a {@link JsonNode} or an object of your own, converted now with a plain Jackson
         *     mapper
         * @return this builder
         */
        public Builder payload(Object payload) {
            this.payload = Json.toTree(payload, Json.PLAIN);
            return this;
        }

        /**
         * The task type's fields, converted with your own mapper (naming, date formats, modules).
         *
         * @param payload the object
         * @param mapper the mapper to convert it with
         * @return this builder
         */
        public Builder payload(Object payload, ObjectMapper mapper) {
            this.payload = Json.toTree(payload, mapper);
            return this;
        }

        /**
         * Where to send the decision.
         *
         * @param callbackUrl a public https URL
         * @return this builder
         */
        public Builder callbackUrl(String callbackUrl) {
            this.callbackUrl = callbackUrl;
            return this;
        }

        /**
         * When the task expires.
         *
         * @param deadlineMinutes 1 to 525600
         * @return this builder
         */
        public Builder deadlineMinutes(int deadlineMinutes) {
            this.deadlineMinutes = deadlineMinutes;
            return this;
        }

        /**
         * Who gets the task first.
         *
         * @param humanId the id of a human of the workspace
         * @return this builder
         */
        public Builder owner(String humanId) {
            this.owner = humanId;
            return this;
        }

        /**
         * Only for a task type with open steps: the human of each open step, every open step and no other.
         *
         * @param approvers the approvers; null or empty sends none
         * @return this builder
         */
        public Builder approvers(List<Approver> approvers) {
            this.approvers = approvers == null ? List.of() : approvers;
            return this;
        }

        /**
         * Only for a task type with {@code chainOverride}: this task's own chain, replacing the task type's whole
         * chain. Not together with approvers or owner.
         *
         * @param chain 1 to 10 steps; null or empty sends none
         * @return this builder
         */
        public Builder chain(List<ChainStep> chain) {
            this.chain = chain == null ? List.of() : chain;
            return this;
        }

        /**
         * How urgent it is.
         *
         * @param urgency {@link Task#NORMAL} (the default) or {@link Task#HIGH}
         * @return this builder
         */
        public Builder urgency(String urgency) {
            this.urgency = urgency;
            return this;
        }

        /**
         * Adds a file for the people answering to download; createTask uploads it first. Up to 10 files in all, shown
         * in the order added.
         *
         * @param file the file
         * @return this builder
         */
        public Builder file(FileUpload file) {
            files.add(file);
            return this;
        }

        /**
         * Adds a file you already uploaded.
         *
         * @param stagedFileId the id from {@link TaskToHuman#uploadAttachment}
         * @return this builder
         */
        public Builder fileId(String stagedFileId) {
            files.add(stagedFileId);
            return this;
        }

        /**
         * Builds the request.
         *
         * @return the request
         */
        public CreateTaskRequest build() {
            return new CreateTaskRequest(this);
        }
    }
}
