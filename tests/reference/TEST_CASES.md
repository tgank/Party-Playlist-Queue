# Executable white-box cases

Design-derived reference core; all cases executed successfully.

| ID | Area | Input | Expected |
|---|---|---|---|
| WB01 | Ranking | Empty entry list | Empty result; input remains unchanged |
| WB02 | Ranking | One queued song A | A is returned |
| WB03 | Ranking | A: 0 votes/0 min; B: 2 votes/0 min | B, A |
| WB04 | Ranking | A waits 4:59; B has 1 vote and waits 0 | B, A; A has no waiting point |
| WB05 | Ranking | A waits exactly 5 min; B has 1 vote/0 min | A, B; score tie resolved by age |
| WB06 | Ranking | A waits 19:59/0 votes; B has 100 votes | B, A; A is not overdue |
| WB07 | Ranking | A waits exactly 20 min/0 votes; B has 100 votes | A, B; max-wait override applies at equality |
| WB08 | Ranking | A waits 25 min/0 votes; B waits 21 min/100 votes | A, B; overdue entries use age |
| WB09 | Ranking | A: 1 vote/10 min; B: 2 votes/5 min | A, B; equal scores use earlier submission |
| WB10 | Ranking | A playing; B queued; C played; D skipped | Only B returned; source list retained |
| WB11 | Ranking | Max wait = 10; A waits 10 min; B has 100 votes | A, B under adjusted limit |
| WB12 | Ranking | Maximum wait 0 | INVALID_WAIT exception |
| WB13 | Adding | Member adds a new song A | One queued entry, zero votes, correct owner/time; one event |
| WB14 | Adding | Different member adds waiting A | Existing entry returned; one vote; no duplicate |
| WB15 | Adding | Member repeats duplicate addition after already voting | Vote stays at one; never toggles off |
| WB16 | Adding | Submitter adds own waiting song again | SELF_VOTE; no mutation or new event |
| WB17 | Adding | Old A is PLAYED; member adds A again | New queued entry; history retained |
| WB18 | Authorization | Guest member adds and votes | Guest action succeeds with distinct guest identity |
| WB19 | Authorization | Outsider attempts to add | NOT_MEMBER; no entry/event |
| WB20 | Authorization | Add into closed room | ROOM_CLOSED; no entry/event |
| WB21 | Adding | Blank track identifier | INVALID_TRACK; no mutation |
| WB22 | Voting | Set vote true twice, then false twice | Counts 1, 1, 0, 0 (idempotent API) |
| WB23 | Voting | Submitter votes on own song | SELF_VOTE; zero votes |
| WB24 | Voting | Vote on PLAYING entry | NOT_QUEUED; zero votes |
| WB25 | Voting | Vote on PLAYED entry | NOT_QUEUED; zero votes |
| WB26 | Voting | Vote on SKIPPED entry | NOT_QUEUED; zero votes |
| WB27 | Voting | Entry belongs to another room | ENTRY_NOT_FOUND; no event |
| WB28 | Playback | No current song; queue A | A becomes sole PLAYING entry; host credentials used |
| WB29 | Playback | Current A ends; B queued | A PLAYED; B sole PLAYING entry |
| WB30 | Playback | Host skips A with B queued | A SKIPPED; B PLAYING |
| WB31 | Playback | Current A ends with no waiting songs | A PLAYED; current null; no extra play call |
| WB32 | Playback | Room starts with no songs | Current null; no Spotify play call |
| WB33 | Authorization | Member requests skip | NOT_HOST; current and queue unchanged |
| WB34 | Failure handling | Playback gateway throws before song selection commits | Current remains PLAYING; next QUEUED; no event; lock released |
| WB35 | Host disconnect | Backup is present, authenticated, connected and Premium | Backup becomes host; backup cleared; queue retained; new credentials |
| WB36 | Host disconnect | No backup designated | Host null; paused; queue preserved |
| WB37 | Host disconnect | backup no longer in room | No transfer; host null; room paused |
| WB38 | Host disconnect | guest backup | No transfer; host null; room paused |
| WB39 | Host disconnect | backup disconnected from Spotify | No transfer; host null; room paused |
| WB40 | Host disconnect | backup lacks Premium | No transfer; host null; room paused |
| WB41 | Host claim | Eligible member claims paused hostless room | Member becomes host; queue retained; unpaused |
| WB42 | Host claim | Guest claims hostless room | INELIGIBLE_HOST; host null |
| WB43 | Host claim | Eligible member claims room already hosted | ALREADY_HOSTED; original host retained |
| WB44 | Host claim | Eligible outsider claims hostless room | NOT_MEMBER; host null |
| WB45 | Settings | Host sets limit 10, then 0 and -1 | 10 accepted; invalid values rejected; value stays 10 |
| WB46 | Settings | Guest tries to change max wait | NOT_HOST; default 20 retained |
| WB47 | Leaving | Member leaves after adding A | Membership removed; queued song and owner retained |
| WB48 | Expiry | Hostless paused time 9:59 then 10:00 | Active before boundary; closes at boundary; one event |
| WB49 | Expiry | No activity 11:59:59 then 12:00:00 | Active before boundary; closes at boundary |
| WB50 | Expiry | Zero members/no songs idle 29:59 then 30:00 | Active before boundary; closes at 30 min |
| WB51 | Concurrency | Two members add same new track simultaneously | One entry; one submitter; exactly one vote from other member |
| WB52 | Concurrency | Two members vote concurrently on third member song | Both votes retained |
| WB53 | Concurrency | Same member sends duplicate true vote concurrently | Exactly one vote retained |
| WB54 | Concurrency | Two eligible members claim host simultaneously | One success, one ALREADY_HOSTED; one transfer |
| WB55 | Lock lifecycle | Rejected self-vote followed by valid vote on other thread | Lock released after rejection; valid operation completes |
| WB56 | Publishing | Successful add, vote, settings and host claim | Every event emitted outside calling thread room lock |
| WB57 | Room isolation | Hold room A lock while room B accepts song | Room B completes before room A unlocks |
