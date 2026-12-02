package party;
import party.PartyCore.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** No external test library required; assertions throw regardless of JVM -ea. */
public final class WhiteBoxTests {
    static final Instant NOW=Instant.parse("2026-11-08T12:00:00Z");
    static int passed,failed;
    static final class TestClock extends Clock {
        Instant now=NOW;
        public ZoneId getZone(){return ZoneOffset.UTC;}
        public Clock withZone(ZoneId z){return this;}
        public Instant instant(){return now;}
    }
    static final class Fixture implements Playback {
        final User h=new User("u:host",true,true,true), a=new User("u:a",true,true,true),
            b=new User("u:b",true,true,true), g=new User("g:a",false,false,false),
            out=new User("u:outsider",true,true,true);
        final TestClock clock=new TestClock();
        final Room r=new Room(h,NOW);
        final AtomicInteger events=new AtomicInteger();
        int playCalls,pauseCalls,transferCalls;
        boolean fail;
        String playHost,transferHost;
        final PartyCore core=new PartyCore(clock,this,room->{
            check(!room.lock.isHeldByCurrentThread()); events.incrementAndGet();
        });
        Fixture(){ for(var u:List.of(a,b,g))r.members.put(u.id(),u); }
        public void play(User h,Entry e){if(fail)throw new IllegalStateException("SPOTIFY_FAILURE");playCalls++;playHost=h.id();}
        public void pause(User h){pauseCalls++;}
        public void transfer(User h){transferCalls++;transferHost=h.id();}
    }
    interface Body {void run(Fixture f) throws Exception;}
    static void test(String id,Body body){try{body.run(new Fixture());passed++;System.out.println("PASS "+id);}catch(Throwable x){failed++;System.out.println("FAIL "+id+" "+x);x.printStackTrace();}}
    static void check(boolean value){if(!value)throw new AssertionError("Condition false");}
    static void eq(Object expected,Object actual){if(!Objects.equals(expected,actual))throw new AssertionError("Expected "+expected+", got "+actual);}
    static void same(Object a,Object b){check(a==b);}
    static void error(String code,Runnable action){try{action.run();throw new AssertionError("Expected "+code);}catch(IllegalStateException x){eq(code,x.getMessage());}}
    static Entry e(String name,long waitSeconds,int votes){var e=new Entry(name,"author:"+name,NOW.minusSeconds(waitSeconds));for(int i=0;i<votes;i++)e.votes.add("v"+i);return e;}
    static List<String> order(List<Entry> es){return PartyCore.rank(es,NOW,20).stream().map(e->e.track).toList();}
    static void parallel(Runnable a,Runnable b)throws Exception{
        var pool=Executors.newFixedThreadPool(2);var ready=new CountDownLatch(2);var start=new CountDownLatch(1);
        try{var jobs=new ArrayList<Future<?>>();for(var task:List.of(a,b))jobs.add(pool.submit(()->{ready.countDown();try{if(!start.await(3,TimeUnit.SECONDS))throw new AssertionError("Start timeout");task.run();}catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);}}));
            check(ready.await(3,TimeUnit.SECONDS));start.countDown();for(var job:jobs)job.get(5,TimeUnit.SECONDS);
        }finally{start.countDown();pool.shutdownNow();}
    }
    static void claim(Fixture f,User u,AtomicInteger wins,AtomicInteger losses){try{f.core.claim(f.r,u);wins.incrementAndGet();}catch(IllegalStateException x){eq("ALREADY_HOSTED",x.getMessage());losses.incrementAndGet();}}
    public static void main(String[] args){
        // WB01: Empty entry list
        // Expected: Empty result; input remains unchanged
        test("WB01", f->{
            eq(List.of(), order(List.of()));
        });
        // WB02: One queued song A
        // Expected: A is returned
        test("WB02", f->{
            eq(List.of("A"), order(List.of(e("A",0,0))));
        });
        // WB03: A: 0 votes/0 min; B: 2 votes/0 min
        // Expected: B, A
        test("WB03", f->{
            eq(List.of("B","A"), order(List.of(e("A",0,0),e("B",0,2))));
        });
        // WB04: A waits 4:59; B has 1 vote and waits 0
        // Expected: B, A; A has no waiting point
        test("WB04", f->{
            eq(List.of("B","A"), order(List.of(e("A",299,0),e("B",0,1))));
        });
        // WB05: A waits exactly 5 min; B has 1 vote/0 min
        // Expected: A, B; score tie resolved by age
        test("WB05", f->{
            eq(List.of("A","B"), order(List.of(e("B",0,1),e("A",300,0))));
        });
        // WB06: A waits 19:59/0 votes; B has 100 votes
        // Expected: B, A; A is not overdue
        test("WB06", f->{
            eq(List.of("B","A"), order(List.of(e("A",1199,0),e("B",0,100))));
        });
        // WB07: A waits exactly 20 min/0 votes; B has 100 votes
        // Expected: A, B; max-wait override applies at equality
        test("WB07", f->{
            eq(List.of("A","B"), order(List.of(e("B",0,100),e("A",1200,0))));
        });
        // WB08: A waits 25 min/0 votes; B waits 21 min/100 votes
        // Expected: A, B; overdue entries use age
        test("WB08", f->{
            eq(List.of("A","B"), order(List.of(e("B",1260,100),e("A",1500,0))));
        });
        // WB09: A: 1 vote/10 min; B: 2 votes/5 min
        // Expected: A, B; equal scores use earlier submission
        test("WB09", f->{
            eq(List.of("A","B"), order(List.of(e("B",300,2),e("A",600,1))));
        });
        // WB10: A playing; B queued; C played; D skipped
        // Expected: Only B returned; source list retained
        test("WB10", f->{
            var a=e("A",0,0);
            a.status=Status.PLAYING;
            var c=e("C",0,0);
            c.status=Status.PLAYED;
            var d=e("D",0,0);
            d.status=Status.SKIPPED;
            var list=new ArrayList<>(List.of(a,e("B",0,0),c,d));
            eq(List.of("B"),order(list));
            eq(4,list.size());
        });
        // WB11: Max wait = 10; A waits 10 min; B has 100 votes
        // Expected: A, B under adjusted limit
        test("WB11", f->{
            eq(List.of("A","B"),PartyCore.rank(List.of(e("B",0,100),e("A",600,0)),NOW,10).stream().map(x->x.track).toList());
        });
        // WB12: Maximum wait 0
        // Expected: INVALID_WAIT exception
        test("WB12", f->{
            try { PartyCore.rank(List.of(),NOW,0);
            throw new AssertionError();
            } catch (IllegalArgumentException ok) { eq("INVALID_WAIT",ok.getMessage());
            };
        });
        // WB13: Member adds a new song A
        // Expected: One queued entry, zero votes, correct owner/time; one event
        test("WB13", f->{
            var a=f.core.add(f.r,f.a,"A");
            eq(1,f.r.entries.size());
            eq(f.a.id(),a.addedBy);
            eq(NOW,a.addedAt);
            eq(0,a.votes.size());
            eq(Status.QUEUED,a.status);
            eq(1,f.events.get());
        });
        // WB14: Different member adds waiting A
        // Expected: Existing entry returned; one vote; no duplicate
        test("WB14", f->{
            var a=f.core.add(f.r,f.a,"A");
            same(a,f.core.add(f.r,f.b,"A"));
            eq(1,a.votes.size());
            eq(1,f.r.entries.size());
        });
        // WB15: Member repeats duplicate addition after already voting
        // Expected: Vote stays at one; never toggles off
        test("WB15", f->{
            var a=f.core.add(f.r,f.a,"A");
            f.core.add(f.r,f.b,"A");
            f.core.add(f.r,f.b,"A");
            eq(Set.of(f.b.id()),a.votes);
            eq(1,f.r.entries.size());
        });
        // WB16: Submitter adds own waiting song again
        // Expected: SELF_VOTE; no mutation or new event
        test("WB16", f->{
            var a=f.core.add(f.r,f.a,"A");
            int n=f.events.get();
            error("SELF_VOTE",()->f.core.add(f.r,f.a,"A"));
            eq(0,a.votes.size());
            eq(1,f.r.entries.size());
            eq(n,f.events.get());
        });
        // WB17: Old A is PLAYED; member adds A again
        // Expected: New queued entry; history retained
        test("WB17", f->{
            var a=f.core.add(f.r,f.a,"A");
            a.status=Status.PLAYED;
            var b=f.core.add(f.r,f.a,"A");
            check(a!=b);
            eq(2,f.r.entries.size());
            eq(Status.QUEUED,b.status);
        });
        // WB18: Guest member adds and votes
        // Expected: Guest action succeeds with distinct guest identity
        test("WB18", f->{
            var a=f.core.add(f.r,f.a,"A");
            f.core.vote(f.r,f.g,a,true);
            eq(Set.of(f.g.id()),a.votes);
            f.core.add(f.r,f.g,"B");
            eq(2,f.r.entries.size());
        });
        // WB19: Outsider attempts to add
        // Expected: NOT_MEMBER; no entry/event
        test("WB19", f->{
            error("NOT_MEMBER",()->f.core.add(f.r,f.out,"A"));
            eq(0,f.r.entries.size());
            eq(0,f.events.get());
        });
        // WB20: Add into closed room
        // Expected: ROOM_CLOSED; no entry/event
        test("WB20", f->{
            f.r.active=false;
            error("ROOM_CLOSED",()->f.core.add(f.r,f.a,"A"));
            eq(0,f.r.entries.size());
            eq(0,f.events.get());
        });
        // WB21: Blank track identifier
        // Expected: INVALID_TRACK; no mutation
        test("WB21", f->{
            error("INVALID_TRACK",()->f.core.add(f.r,f.a," "));
            eq(0,f.r.entries.size());
        });
        // WB22: Set vote true twice, then false twice
        // Expected: Counts 1, 1, 0, 0 (idempotent API)
        test("WB22", f->{
            var a=f.core.add(f.r,f.a,"A");
            f.core.vote(f.r,f.b,a,true);
            eq(1,a.votes.size());
            f.core.vote(f.r,f.b,a,true);
            eq(1,a.votes.size());
            f.core.vote(f.r,f.b,a,false);
            eq(0,a.votes.size());
            f.core.vote(f.r,f.b,a,false);
            eq(0,a.votes.size());
        });
        // WB23: Submitter votes on own song
        // Expected: SELF_VOTE; zero votes
        test("WB23", f->{
            var a=f.core.add(f.r,f.a,"A");
            error("SELF_VOTE",()->f.core.vote(f.r,f.a,a,true));
            eq(0,a.votes.size());
        });
        // WB24: Vote on PLAYING entry
        // Expected: NOT_QUEUED; zero votes
        test("WB24", f->{
            var a=f.core.add(f.r,f.a,"A");
            a.status=Status.PLAYING;
            error("NOT_QUEUED",()->f.core.vote(f.r,f.b,a,true));
            eq(0,a.votes.size());
        });
        // WB25: Vote on PLAYED entry
        // Expected: NOT_QUEUED; zero votes
        test("WB25", f->{
            var a=f.core.add(f.r,f.a,"A");
            a.status=Status.PLAYED;
            error("NOT_QUEUED",()->f.core.vote(f.r,f.b,a,true));
            eq(0,a.votes.size());
        });
        // WB26: Vote on SKIPPED entry
        // Expected: NOT_QUEUED; zero votes
        test("WB26", f->{
            var a=f.core.add(f.r,f.a,"A");
            a.status=Status.SKIPPED;
            error("NOT_QUEUED",()->f.core.vote(f.r,f.b,a,true));
            eq(0,a.votes.size());
        });
        // WB27: Entry belongs to another room
        // Expected: ENTRY_NOT_FOUND; no event
        test("WB27", f->{
            error("ENTRY_NOT_FOUND",()->f.core.vote(f.r,f.b,e("A",0,0),true));
            eq(0,f.events.get());
        });
        // WB28: No current song; queue A
        // Expected: A becomes sole PLAYING entry; host credentials used
        test("WB28", f->{
            var a=f.core.add(f.r,f.a,"A");
            f.core.next(f.r,f.h,false);
            same(a,f.r.current);
            eq(Status.PLAYING,a.status);
            eq(f.h.id(),f.playHost);
            eq(1,f.playCalls);
            eq(1L,f.r.entries.stream().filter(x->x.status==Status.PLAYING).count());
        });
        // WB29: Current A ends; B queued
        // Expected: A PLAYED; B sole PLAYING entry
        test("WB29", f->{
            var a=f.core.add(f.r,f.a,"A");
            f.core.next(f.r,f.h,false);
            var b=f.core.add(f.r,f.b,"B");
            f.core.next(f.r,f.h,false);
            eq(Status.PLAYED,a.status);
            same(b,f.r.current);
            eq(Status.PLAYING,b.status);
            eq(1L,f.r.entries.stream().filter(x->x.status==Status.PLAYING).count());
        });
        // WB30: Host skips A with B queued
        // Expected: A SKIPPED; B PLAYING
        test("WB30", f->{
            var a=f.core.add(f.r,f.a,"A");
            f.core.next(f.r,f.h,false);
            var b=f.core.add(f.r,f.b,"B");
            f.core.next(f.r,f.h,true);
            eq(Status.SKIPPED,a.status);
            same(b,f.r.current);
        });
        // WB31: Current A ends with no waiting songs
        // Expected: A PLAYED; current null; no extra play call
        test("WB31", f->{
            var a=f.core.add(f.r,f.a,"A");
            f.core.next(f.r,f.h,false);
            f.core.next(f.r,f.h,false);
            eq(Status.PLAYED,a.status);
            eq(null,f.r.current);
            eq(1,f.playCalls);
        });
        // WB32: Room starts with no songs
        // Expected: Current null; no Spotify play call
        test("WB32", f->{
            f.core.next(f.r,f.h,false);
            eq(null,f.r.current);
            eq(0,f.playCalls);
        });
        // WB33: Member requests skip
        // Expected: NOT_HOST; current and queue unchanged
        test("WB33", f->{
            var a=f.core.add(f.r,f.a,"A");
            error("NOT_HOST",()->f.core.next(f.r,f.a,true));
            eq(Status.QUEUED,a.status);
            eq(0,f.playCalls);
        });
        // WB34: Playback gateway throws before song selection commits
        // Expected: Current remains PLAYING; next QUEUED; no event; lock released
        test("WB34", f->{
            var a=f.core.add(f.r,f.a,"A");
            f.core.next(f.r,f.h,false);
            var b=f.core.add(f.r,f.b,"B");
            int n=f.events.get();
            f.fail=true;
            error("SPOTIFY_FAILURE",()->f.core.next(f.r,f.h,false));
            same(a,f.r.current);
            eq(Status.PLAYING,a.status);
            eq(Status.QUEUED,b.status);
            eq(n,f.events.get());
            check(!f.r.lock.isLocked());
        });
        // WB35: Backup is present, authenticated, connected and Premium
        // Expected: Backup becomes host; backup cleared; queue retained; new credentials
        test("WB35", f->{
            var a=f.core.add(f.r,f.a,"A");
            f.r.backup=f.b;
            f.core.disconnect(f.r);
            same(f.b,f.r.host);
            eq(null,f.r.backup);
            check(!f.r.paused);
            same(a,f.r.entries.get(0));
            eq(f.b.id(),f.transferHost);
            eq(1,f.pauseCalls);
        });
        // WB36: No backup designated
        // Expected: Host null; paused; queue preserved
        test("WB36", f->{
            var a=f.core.add(f.r,f.a,"A");
            f.core.disconnect(f.r);
            eq(null,f.r.host);
            check(f.r.paused);
            eq(NOW,f.r.hostLostAt);
            same(a,f.r.entries.get(0));
            eq(0,f.transferCalls);
        });
        // WB37: backup no longer in room
        // Expected: No transfer; host null; room paused
        test("WB37", f->{
            f.r.backup=f.out;
            f.core.disconnect(f.r);
            eq(null,f.r.host);
            check(f.r.paused);
            eq(0,f.transferCalls);
        });
        // WB38: guest backup
        // Expected: No transfer; host null; room paused
        test("WB38", f->{
            f.r.backup=f.g;
            f.core.disconnect(f.r);
            eq(null,f.r.host);
            check(f.r.paused);
            eq(0,f.transferCalls);
        });
        // WB39: backup disconnected from Spotify
        // Expected: No transfer; host null; room paused
        test("WB39", f->{
            var u=new User("noSpotify",true,false,true);
            f.r.members.put(u.id(),u);
            f.r.backup=u;
            f.core.disconnect(f.r);
            eq(null,f.r.host);
            check(f.r.paused);
            eq(0,f.transferCalls);
        });
        // WB40: backup lacks Premium
        // Expected: No transfer; host null; room paused
        test("WB40", f->{
            var u=new User("free",true,true,false);
            f.r.members.put(u.id(),u);
            f.r.backup=u;
            f.core.disconnect(f.r);
            eq(null,f.r.host);
            check(f.r.paused);
            eq(0,f.transferCalls);
        });
        // WB41: Eligible member claims paused hostless room
        // Expected: Member becomes host; queue retained; unpaused
        test("WB41", f->{
            f.core.disconnect(f.r);
            var a=f.core.add(f.r,f.a,"A");
            f.core.claim(f.r,f.b);
            same(f.b,f.r.host);
            check(!f.r.paused);
            eq(null,f.r.hostLostAt);
            same(a,f.r.entries.get(0));
            eq(f.b.id(),f.transferHost);
        });
        // WB42: Guest claims hostless room
        // Expected: INELIGIBLE_HOST; host null
        test("WB42", f->{
            f.core.disconnect(f.r);
            error("INELIGIBLE_HOST",()->f.core.claim(f.r,f.g));
            eq(null,f.r.host);
        });
        // WB43: Eligible member claims room already hosted
        // Expected: ALREADY_HOSTED; original host retained
        test("WB43", f->{
            error("ALREADY_HOSTED",()->f.core.claim(f.r,f.b));
            same(f.h,f.r.host);
        });
        // WB44: Eligible outsider claims hostless room
        // Expected: NOT_MEMBER; host null
        test("WB44", f->{
            f.core.disconnect(f.r);
            error("NOT_MEMBER",()->f.core.claim(f.r,f.out));
            eq(null,f.r.host);
        });
        // WB45: Host sets limit 10, then 0 and -1
        // Expected: 10 accepted; invalid values rejected; value stays 10
        test("WB45", f->{
            f.core.settings(f.r,f.h,10);
            eq(10,f.r.maxWait);
            error("INVALID_WAIT",()->f.core.settings(f.r,f.h,0));
            error("INVALID_WAIT",()->f.core.settings(f.r,f.h,-1));
            eq(10,f.r.maxWait);
        });
        // WB46: Guest tries to change max wait
        // Expected: NOT_HOST; default 20 retained
        test("WB46", f->{
            error("NOT_HOST",()->f.core.settings(f.r,f.g,10));
            eq(20,f.r.maxWait);
        });
        // WB47: Member leaves after adding A
        // Expected: Membership removed; queued song and owner retained
        test("WB47", f->{
            var a=f.core.add(f.r,f.a,"A");
            f.core.leave(f.r,f.a);
            check(!f.r.members.containsKey(f.a.id()));
            same(a,f.r.entries.get(0));
            eq(Status.QUEUED,a.status);
            eq(f.a.id(),a.addedBy);
        });
        // WB48: Hostless paused time 9:59 then 10:00
        // Expected: Active before boundary; closes at boundary; one event
        test("WB48", f->{
            f.core.disconnect(f.r);
            f.clock.now=NOW.plusSeconds(599);
            check(!f.core.expire(f.r));
            f.clock.now=NOW.plusSeconds(600);
            int n=f.events.get();
            check(f.core.expire(f.r));
            check(!f.r.active);
            eq(n+1,f.events.get());
            check(!f.core.expire(f.r));
            eq(n+1,f.events.get());
        });
        // WB49: No activity 11:59:59 then 12:00:00
        // Expected: Active before boundary; closes at boundary
        test("WB49", f->{
            f.clock.now=NOW.plusSeconds(43199);
            check(!f.core.expire(f.r));
            f.clock.now=NOW.plusSeconds(43200);
            check(f.core.expire(f.r));
        });
        // WB50: Zero members/no songs idle 29:59 then 30:00
        // Expected: Active before boundary; closes at 30 min
        test("WB50", f->{
            f.r.members.clear();
            f.r.host=null;
            f.clock.now=NOW.plusSeconds(1799);
            check(!f.core.expire(f.r));
            f.clock.now=NOW.plusSeconds(1800);
            check(f.core.expire(f.r));
        });
        // WB51: Two members add same new track simultaneously
        // Expected: One entry; one submitter; exactly one vote from other member
        test("WB51", f->{
            parallel(()->f.core.add(f.r,f.a,"A"),()->f.core.add(f.r,f.b,"A"));
            eq(1,f.r.entries.size());
            var a=f.r.entries.get(0);
            eq(1,a.votes.size());
            check(!a.votes.contains(a.addedBy));
        });
        // WB52: Two members vote concurrently on third member song
        // Expected: Both votes retained
        test("WB52", f->{
            var a=f.core.add(f.r,f.h,"A");
            parallel(()->f.core.vote(f.r,f.a,a,true),()->f.core.vote(f.r,f.b,a,true));
            eq(Set.of(f.a.id(),f.b.id()),a.votes);
        });
        // WB53: Same member sends duplicate true vote concurrently
        // Expected: Exactly one vote retained
        test("WB53", f->{
            var a=f.core.add(f.r,f.a,"A");
            parallel(()->f.core.vote(f.r,f.b,a,true),()->f.core.vote(f.r,f.b,a,true));
            eq(Set.of(f.b.id()),a.votes);
        });
        // WB54: Two eligible members claim host simultaneously
        // Expected: One success, one ALREADY_HOSTED; one transfer
        test("WB54", f->{
            f.core.disconnect(f.r);
            var wins=new AtomicInteger();
            var losses=new AtomicInteger();
            parallel(()->claim(f,f.a,wins,losses),()->claim(f,f.b,wins,losses));
            eq(1,wins.get());
            eq(1,losses.get());
            eq(1,f.transferCalls);
            check(f.r.host==f.a || f.r.host==f.b);
        });
        // WB55: Rejected self-vote followed by valid vote on other thread
        // Expected: Lock released after rejection; valid operation completes
        test("WB55", f->{
            var a=f.core.add(f.r,f.a,"A");
            error("SELF_VOTE",()->f.core.vote(f.r,f.a,a,true));
            check(!f.r.lock.isLocked());
            parallel(()->f.core.vote(f.r,f.b,a,true),()->{});
            eq(1,a.votes.size());
        });
        // WB56: Successful add, vote, settings and host claim
        // Expected: Every event emitted outside calling thread room lock
        test("WB56", f->{
            f.core.add(f.r,f.a,"A");
            f.core.vote(f.r,f.b,f.r.entries.get(0),true);
            f.core.settings(f.r,f.h,10);
            f.core.disconnect(f.r);
            f.core.claim(f.r,f.b);
            eq(5,f.events.get());
        });
        // WB57: Hold room A lock while room B accepts song
        // Expected: Room B completes before room A unlocks
        test("WB57", f->{
            var other=new Room(f.h,NOW);
            other.members.put(f.a.id(),f.a);
            f.r.lock.lock();
            try { var pool=Executors.newSingleThreadExecutor();
            try { pool.submit(()->f.core.add(other,f.a,"B")).get(3,TimeUnit.SECONDS);
            eq(1,other.entries.size());
            } finally { pool.shutdownNow();
            } } finally { f.r.lock.unlock();
            };
        });
        System.out.println("RESULT: "+passed+" passed; "+failed+" failed");
        if(failed>0)System.exit(1);
    }
}
