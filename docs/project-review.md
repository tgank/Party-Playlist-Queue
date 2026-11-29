# Chronological project review

Reviewed November 25, 2026. Source: the shared [Team 4 Drive folder](https://drive.google.com/drive/folders/1pFNYpbc4Y5tEy6LA86iLhMXPihOuV_CR), including its Instructions and Week 5 test-code subfolders. Dates below follow the milestones, rather than file modification order. Personal contact information is intentionally omitted from this repository.

| Stage | What it established | Effect on this contribution |
| --- | --- | --- |
| [Proposal](https://docs.google.com/document/d/1k-Is5GjNyKC9XEoK288LhJqusz3NOtmp1YIruU1STJM/edit), October 4 milestone | Selected a collaborative Spotify-style party queue after considering other ideas; Java server synchronizes votes and persists data | Implement a party-music schema; ignore discarded app ideas |
| [Week 2 requirements](https://docs.google.com/document/d/1kFpMoE9MipFocaYX0HJ5LZPBRmPqUuEaOwLMH-qJoCg/edit), October 18 | Accounts/guests, create/join rooms, queue/votes, waiting-time fairness, synchronized clients, persistence and concurrent use | Distinct user/guest identities; relational constraints and shared foundations |
| [Week 3 specifications](https://docs.google.com/document/d/1bjUAY2Vl8VVRTC_eFSyoIRp49kMdFtuBWtI9qd8Qc0g/edit), October 25 | Guests join but cannot host; Spotify-connected hosts; six-character invites; duplicate songs become votes; summaries retain contributions | Preserve actor identity/history; store Spotify tokens server-side; encode distinct host and participant roles |
| [Week 4 design](https://docs.google.com/document/d/1Jy2aHcM7pIYKXKAAVrBtr6pZQHDsIbNos5kO2YHYyyM/edit), November 1 | Java 17, Tomcat 10.1/Jakarta, MySQL 8, Gson, BCrypt; eight-table SQL schema, UI mockups, servlet hierarchy, endpoint list, locks and ranking | Implement those technologies and the Member 1 classes. Inspected the embedded class diagram in the PDF export; it also requires RoomMembership. Record contradictions rather than silently copying incompatible SQL |
| [Week 5 testing plan](https://docs.google.com/document/d/1MV1JdIeVyggAfZ8dmfEusddsaku6_qa3XkYwEEj8fvA/edit), November 8 | 45 browser cases, white-box/unit/regression/stress plans, application integration work still needed | Add focused database/helper tests; do not claim whole-app coverage |
| [Week 5 reference code](https://drive.google.com/drive/folders/1pzT-l3OJD5CHWIWW8eYR7Sw8DYib0k9S) | PartyCore.java and WhiteBoxTests.java implement 57 tests of an in-memory reference; README, case matrix and recorded results explicitly exclude JDBC/servlets/OAuth/UI/WebSockets | Read both Java sources and reran all 57 tests separately. Do not install reference services into production or take teammates' features |
| [Week 6 deployment](https://docs.google.com/document/d/1v2wI1yW_PNRFh2AqHtt7drSSWeCTVkkRyKN5oTGZuDM/edit), November 15 | Reproducible Java/Tomcat/MySQL deployment, private config, schema verification, consistent context path and one app instance | Supply Maven WAR build, real config filename, pool settings, schema/verify scripts and exact setup instructions to replace placeholders |
| [Week 7 assignments](https://docs.google.com/document/d/1xAOkJdcJkg558PnQ0eDnkoatu51Abw6MBcYbvzvleH4/edit), November 16–22 meeting | Kenzie owns Member 1: DB/core models/base servlet. Other members own feature DAOs/services/UI. Shared skeleton is needed first | Limit implementation to shared foundations; map interfaces and remaining decisions in handoff.md |

## Application behavior understood

UpNext lets a logged-in Spotify-connected host run a music room. Guests and logged-in members join with a case-sensitive six-character invitation, search songs, queue them, and vote. The server prevents self-votes and duplicate waiting songs; a duplicate add by another member becomes a single upvote. Ranking uses votes plus one point per full five minutes of waiting. At the configured maximum wait (20 minutes by default), overdue tracks outrank ordinary tracks, with earlier submissions winning ties. The currently playing song is outside the waiting queue.

Host controls include playback, removal, backup designation and room closing. Disconnect transfers to an eligible backup; otherwise the room pauses and an eligible logged-in member may claim host. Per-room locks and database transactions coordinate concurrent changes; WebSockets broadcast after commit/unlock. Leaving preserves submissions. Summaries show contributions and listening history; registered users retain account statistics.

## Course and submission requirements

The [milestones rubric](https://drive.google.com/file/d/1OwbSEZXFEHKRV4bauEa_eI9quIfo4pSL/view) requires authenticated/guest differences, Java server logic, multithreading and networking, a graphical interface, and compiled project documentation. No JSP or Java UX. Final code and combined documentation are due December 4; presentation is listed for December 12. These are the dates in the supplied rubric, not a live course-calendar check.

The [presentation rubric](https://drive.google.com/file/d/19ud7SJsIO-410LZdF0FEKDCU91qTAQiJ/view) covers explanation and demonstration of data structures, tools, design decisions, networking and multithreading. Executed tests are documented separately from planned integration checks. Individual submission records are maintained separately from the source package.

The [recording instructions](https://drive.google.com/file/d/1OgDsyzZzzE817NLLEemkAWb2tbDZxNYk/view) call for two recordings: slides up to eight minutes, demo up to ten, combined up to fifteen. Everyone must speak; timestamp index files and the final slides, combined docs PDF, code ZIP and recordings go in the final team ZIP. Packaging the whole team's submission remains with the integration owner.

## Issues found

The end of Week 4 contains an unrelated ClassScheduler example. It is not part of UpNext. The actual music-app sections conflict on waiting status names, nullable hosts, deletion behavior, WebSocket routing and idle expiration. Week 6 contains placeholder filenames and multiple example context roots. Week 7 does not clearly name the eighth integration owner. See handoff.md for the foundation's choices and the decisions that still require team agreement.
