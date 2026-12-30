# oj-submission-service

Submissions for My Online Judge: accepting a submission (cooldown, the problem's judge spec over gRPC from
problem-service), dispatching it to the judge workers (`submission.requested`, through a transactional outbox),
recording verdicts (`submission.judged`, consumer group `judge-api-results`), streaming them to the browser
(SSE, fanned out over Redis), the reconcile job for stuck submissions, the language list and the judge-server
registry. It is what remained of the judge-api monolith; this repo carries judge-api's history, and became a
service of its own with its own database in sub-project 3b.

| Port | Purpose |
|---|---|
| 8000 | API — the api-gateway routes `/api/v1/{submissions,languages,judge-servers}/**` and `/api/v1/audit/submission` here; the sandboxes post their heartbeat to `/api/judge_server_heartbeat` |
| 8081 | actuator: `/actuator/health`, `/actuator/prometheus` (dev/prod profiles) |

Configuration comes from `judge-deployment/.env.submission` (see `.env.submission.example` there): its own
Postgres (`submission-db`, schema by Flyway `V1` = the live tables, `V2` = the languages), plus Kafka, Redis, the
judge-server token and problem-service's gRPC address through the compose file. Under the `tls` profile the gRPC
calls use mutual TLS: this service's certificate (CN `submission-service`) replaced the service token.

Events: `submission.requested` (to the workers) and `oj.submission.events` (`SubmissionVerdictRecorded`, to
problem-service's statistics) leave through `t_outbox`; alert `OutboxBacklogStale` fires when a row waits over a
minute. Every `SubmissionVerdictRecorded`, the reconcile job's SYSTEM_ERROR included, carries the submission's
generation (`rejudgeCount`, oj-common 0.10.0) the verdict was stored under: the relay's passes can send two verdicts
of one submission out of order, and problem-service keeps the newer one by it.

Points (V13): when the problem has points, `submission.judged` carries `score` and `maxScore`, and each of its `details`
`points` and `subtask`; they are stored with the verdict and shown to the submitter. Some points without passing every
test is status 8, Partially accepted, which counts as not solved everywhere. A rejudge clears the score; changing a
problem's points does not, until its submissions are rejudged.

Rolling back below V13: the older version cannot read `points` and `subtask` in the stored `details`, so a scored
submission, and every list that holds one, answers 500. Take them out; the score columns stay, and a rejudge on V13
brings the points per test back:

```sql
UPDATE t_submissions SET details = (SELECT jsonb_agg(d - 'points' - 'subtask' ORDER BY i)
    FROM jsonb_array_elements(details) WITH ORDINALITY AS t(d, i)) WHERE max_score IS NOT NULL;
```

Live stream (`GET /api/v1/submissions/{id}/stream`, SSE): while a submission is judged the stream carries a `started`
event (`{"status": 7}`, from the worker's `submission.started`, consumer group `submission-started`; also sent at
subscribe time when the row is already JUDGING) and one `progress` event per judged case (`{testCase, result, error,
cpuTime, realTime, memory, total}`, from the worker's `submission.progress`, group `submission-progress`; never the
program's output), then the single `verdict` event with the full `SubmissionResponseDto`, and completes. Starts and
progress are advisory: they are not stored, they are fanned out across instances over the Redis channel `oj.judging`
(the verdict over `oj.verdicts`), and a lost one leaves only a gap the verdict fills. A record of either topic the
consumer gives up on is dropped, not dead-lettered.

Public statistics (`GET /api/v1/users/{id}/stats`): while a contest's scoreboard is frozen, a user's submissions to that
contest are left out for everyone but that user (problem-service says which contests, `ListFrozenContests`). When
problem-service cannot answer, every contest submission is left out, so a hidden result never shows.

Similar solutions: `GET /api/v1/submissions/similarity?contestId=&problemSlug=` (`submission:read_any`) compares each
contestant's last accepted solution with the others' in the same language (C and C++ count as one). Names, comments,
numbers, strings and layout are set aside, then runs of 8 tokens are fingerprinted (winnowing); it answers the 50 most
alike pairs from 60 % up, without their code. At most the newest 1,000 solutions are compared, those under 40 tokens
are left out, one report runs at a time per instance (429 `SIMILARITY_BUSY`), and nothing is stored. The percentage is
a reason to read both, not proof: short problems have few ways to be solved.

Languages: `GET /api/v1/languages` is the public list of enabled ones. With `language:update` (SYS_ROOT only),
`GET /api/v1/languages/all` adds the disabled ones and `PUT /api/v1/languages/{id}` (`disabled`, `compileCommand`,
`compileMaxMemory` in bytes, 16 MB to 4 GB, or -1 for no limit) changes one. A disabled language takes no new submission; its
old ones open and can be rejudged. The run command is not editable: Java's holds the policy that keeps a submission off the test
data. C++'s compile command also compiles the checkers.

Admin writes are logged in `t_admin_audit`, read at `GET /api/v1/audit/submission` (`audit:read`, SYS_ROOT only).

## Build and test

`oj-common` must be installed first (`./mvnw install` in the sibling `oj-common` repo). Use `./mvnw`
(Maven 3.9.9): oj-common's protobuf plugin needs Maven 3.9.6 or later.

    ./mvnw verify '-Djunit.jupiter.conditions.deactivate=org.testcontainers.*'

Docker builds compile `oj-common` from the named build context:
`docker build --build-context oj-common=../oj-common .`
