// Samples and output field labels. The task bodies are copies of the repository's fixtures (fixtures/api/*.json, the
// docs' examples checked against the real API); test/samples.test.mjs fails when they drift apart.

/** fixtures/api/get-resolved.json: a finished, approved task with a comment. */
export const resolvedTask = {
  id: '01a1e3a7-6489-7106-aa3a-c976287f9999',
  state: 'resolved',
  task_type: 'approve_refund',
  title: 'Refund €249 to order #4821?',
  test: false,
  owner: null,
  expires_at: '2026-11-16T11:19:20.713Z',
  created_at: '2026-11-16T09:19:20.713Z',
  finished_at: '2026-11-16T09:19:54.377Z',
  escalations: 0,
  decision: {
    action: 'approved',
    by: { id: '01a1dcba-b57a-7aa2-b6b1-05d81545c2ba', name: 'Ana' },
    at: '2026-11-16T09:19:54.377Z',
    automatic: false,
    reason: null,
    comment: 'Photos confirm the damage.',
    payload: null,
  },
  payload: { order_id: '4821', amount: 249, reason: 'Arrived damaged', customer_email: 'marta@example.com' },
  payload_sha256: '77d21b5d074a3fa4dca6ed88891f798696041c64eca3e26e7d5d3a7f91d747ef',
};

/**
 * A file sent with a decision (PublicAttachmentView), as this app returns it: with `file`, the file itself for later
 * steps (Zapier downloads it only when a step uses it). Not in the fixtures: test/samples.test.mjs checks its keys
 * against the OpenAPI schema instead.
 */
export const sampleAttachment = {
  id: '01a1e3a8-0b6e-7c1d-9f0a-3c5d2e8b4a11',
  field: 'photo',
  name: 'damage.jpg',
  size: 482113,
  content_type: 'image/jpeg',
  sha256: '9f2c4e1a7b3d5f60812e4c9a0b7d6e5f4a3b2c1d0e9f8a7b6c5d4e3f2a1b0c9d',
  url: 'https://api.tasktohuman.com/v1/tasks/01a1e3a7-6489-7106-aa3a-c976287f9999/attachments/01a1e3a8-0b6e-7c1d-9f0a-3c5d2e8b4a11',
  file: 'SAMPLE FILE',
};

/** The finished task of the samples, with one file sent with the decision. */
export const resolvedTaskWithFile = {
  ...resolvedTask,
  decision: { ...resolvedTask.decision, attachments: [sampleAttachment] },
};

/** fixtures/api/create.json: a task just created. */
export const createdTask = {
  id: '01a1e3a7-6489-7106-aa3a-c976287f9999',
  state: 'notified',
  task_type: 'approve_refund',
  title: 'Refund €249 to order #4821?',
  test: false,
  owner: { id: '01a1dcba-b57a-7aa2-b6b1-05d81545c2ba', name: 'Ana' },
  expires_at: '2026-11-16T11:19:20.7134083Z',
  created_at: '2026-11-16T09:19:20.7134083Z',
  finished_at: null,
  escalations: 0,
  decision: null,
};

/** fixtures/api/cancel.json: a cancelled task. */
export const cancelledTask = {
  id: '01a1e3a7-6cee-70ef-995d-129e212beeb0',
  state: 'cancelled',
  task_type: 'approve_refund',
  title: 'Refund request for order #4822',
  test: false,
  owner: null,
  expires_at: null,
  created_at: '2026-11-16T09:19:22.862Z',
  finished_at: '2026-11-16T09:19:30.777Z',
  escalations: 0,
  decision: {
    action: 'cancelled',
    by: null,
    at: '2026-11-16T09:19:30.7778539Z',
    automatic: false,
    reason: null,
    comment: null,
    payload: null,
  },
  payload: { order_id: '4822', amount: 249, customer_email: 'marta@example.com' },
  payload_sha256: 'c039eb0d560cb51766cf4a79e918bb20fb9985d39019df3338182d872199434a',
};

/** Labels for the common paths of a task (Zapier flattens nested keys with "__"). */
export const taskOutputFields = [
  { key: 'id', label: 'Task ID' },
  { key: 'state', label: 'State' },
  { key: 'task_type', label: 'Task Type' },
  { key: 'title', label: 'Title' },
  { key: 'test', label: 'Test Task', type: 'boolean' as const },
  { key: 'created_at', label: 'Created At', type: 'datetime' as const },
  { key: 'expires_at', label: 'Expires At', type: 'datetime' as const },
  { key: 'finished_at', label: 'Finished At', type: 'datetime' as const },
  { key: 'decision__action', label: 'Decision' },
  { key: 'decision__automatic', label: 'Decided Automatically', type: 'boolean' as const },
  { key: 'decision__comment', label: 'Comment' },
  { key: 'decision__by__name', label: 'Decided By' },
  { key: 'decision__reason', label: 'Expiry Reason' },
];

/**
 * The files of a decision, as line items (Zapier's `{{parent}}[]{{key}}` form for line-item fields). `file` is the file
 * itself, for a later step's file field.
 */
export const attachmentOutputFields = [
  { key: 'decision__attachments[]file', label: 'File', type: 'file' as const },
  { key: 'decision__attachments[]name', label: 'File Name' },
  { key: 'decision__attachments[]content_type', label: 'File Type' },
  { key: 'decision__attachments[]size', label: 'File Size (Bytes)', type: 'integer' as const },
  { key: 'decision__attachments[]field', label: 'File Field' },
  { key: 'decision__attachments[]id', label: 'File ID' },
  { key: 'decision__attachments[]sha256', label: 'File SHA-256' },
  { key: 'decision__attachments[]removed', label: 'File Removed', type: 'boolean' as const },
];

/** The files the task was created with, as line items like the decision's files; `file` is the file itself. */
export const taskFileOutputFields = [
  { key: 'files[]file', label: 'Task File', type: 'file' as const },
  { key: 'files[]name', label: 'Task File Name' },
  { key: 'files[]content_type', label: 'Task File Type' },
  { key: 'files[]size', label: 'Task File Size (Bytes)', type: 'integer' as const },
  { key: 'files[]id', label: 'Task File ID' },
  { key: 'files[]sha256', label: 'Task File SHA-256' },
  { key: 'files[]removed', label: 'Task File Removed', type: 'boolean' as const },
];

/** The outputs of an operation that returns a finished task: the common paths, the decision's files and the task's files. */
export const finishedTaskOutputFields = [...taskOutputFields, ...attachmentOutputFields, ...taskFileOutputFields];

/** The trigger's de-duplication key: id and finished_at together, so a task reopened and finished again triggers again. */
export const triggerOutputFields = finishedTaskOutputFields.map((field) =>
  field.key === 'id' || field.key === 'finished_at' ? { ...field, primary: true } : field,
);
