package com.tasktohuman;

import java.time.Instant;

/**
 * Which tasks to list. Newest first; with {@code finishedAfter}, only finished tasks, oldest finished first. Whatever
 * is null is left out of the query.
 *
 * @param state only tasks in this state
 * @param taskType only tasks of this type
 * @param createdAfter only tasks created after this time
 * @param createdBefore only tasks created before this time
 * @param finishedAfter only finished tasks whose {@code finishedAt} is at or after this time
 * @param cursor the {@code nextCursor} of the page before; null for the first page
 * @param limit 1 to 100, default 50; with details 1 to 25, default 25
 * @param details every task as {@link TaskToHuman#getTask} returns it; only with {@code finishedAfter}
 */
public record ListTasksRequest(
        String state,
        String taskType,
        Instant createdAfter,
        Instant createdBefore,
        Instant finishedAfter,
        String cursor,
        Integer limit,
        boolean details) {
    /**
     * Starts a request without any filter.
     *
     * @return a builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * The same request for another page.
     *
     * @param cursor the {@code nextCursor} of the page before
     * @return a copy
     */
    public ListTasksRequest withCursor(String cursor) {
        return new ListTasksRequest(
                state, taskType, createdAfter, createdBefore, finishedAfter, cursor, limit, details);
    }

    ListTasksRequest withLimit(int limit) {
        return new ListTasksRequest(
                state, taskType, createdAfter, createdBefore, finishedAfter, cursor, limit, details);
    }

    /** Builds a {@link ListTasksRequest}. */
    public static final class Builder {
        private String state;
        private String taskType;
        private Instant createdAfter;
        private Instant createdBefore;
        private Instant finishedAfter;
        private String cursor;
        private Integer limit;
        private boolean details;

        private Builder() {}

        /**
         * Only tasks in this state.
         *
         * @param state see the constants of {@link Task}
         * @return this builder
         */
        public Builder state(String state) {
            this.state = state;
            return this;
        }

        /**
         * Only tasks of this type.
         *
         * @param taskType the task type's key
         * @return this builder
         */
        public Builder taskType(String taskType) {
            this.taskType = taskType;
            return this;
        }

        /**
         * Only tasks created after this time.
         *
         * @param createdAfter the time
         * @return this builder
         */
        public Builder createdAfter(Instant createdAfter) {
            this.createdAfter = createdAfter;
            return this;
        }

        /**
         * Only tasks created before this time.
         *
         * @param createdBefore the time
         * @return this builder
         */
        public Builder createdBefore(Instant createdBefore) {
            this.createdBefore = createdBefore;
            return this;
        }

        /**
         * Only finished tasks whose {@code finishedAt} is at or after this time, oldest finished first. When you poll,
         * send the latest {@code finishedAt} you have seen minus a margin (for example one minute) and skip the ids you
         * already handled: a task can appear shortly after one with a later {@code finishedAt}.
         *
         * @param finishedAfter the time
         * @return this builder
         */
        public Builder finishedAfter(Instant finishedAfter) {
            this.finishedAfter = finishedAfter;
            return this;
        }

        /**
         * Which page.
         *
         * @param cursor the {@code nextCursor} of the page before; null for the first page
         * @return this builder
         */
        public Builder cursor(String cursor) {
            this.cursor = cursor;
            return this;
        }

        /**
         * The page size.
         *
         * @param limit 1 to 100; with details, 1 to 25
         * @return this builder
         */
        public Builder limit(int limit) {
            this.limit = limit;
            return this;
        }

        /**
         * Returns every task as {@link TaskToHuman#getTask} does (payload, comments, response fields, attachments).
         * Only with {@link #finishedAfter}.
         *
         * @return this builder
         */
        public Builder withDetails() {
            this.details = true;
            return this;
        }

        /**
         * Builds the request.
         *
         * @return the request
         */
        public ListTasksRequest build() {
            return new ListTasksRequest(
                    state, taskType, createdAfter, createdBefore, finishedAfter, cursor, limit, details);
        }
    }
}
