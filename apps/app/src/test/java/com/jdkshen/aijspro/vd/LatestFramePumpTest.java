package com.jdkshen.aijspro.vd;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.junit.Test;

/** Tests execute the actual patch class; Android pixels/IPC are NOT exercised here. */
public final class LatestFramePumpTest {
  private int passed;
  static void check(boolean condition, String message) {
    if (!condition) throw new AssertionError(message);
  }
  private void test(String name, Runnable body) {
    body.run();
    passed++;
    System.out.println("PASS " + name);
  }
  static final class Frame implements AutoCloseable {
    final String text;
    int closed;
    boolean badClose;
    Frame(String text) { this.text = text; }
    @Override public void close() {
      if (++closed != 1) throw new AssertionError("double close " + text);
      if (badClose) throw new IllegalStateException("close fault");
    }
  }
  static final class Task {
    Runnable action;
    long at;
    long order;
    Task(Runnable r, long at, long order) { action=r; this.at=at; this.order=order; }
  }
  static final class Loop implements LatestFramePump.Loop {
    final Thread owner = Thread.currentThread();
    long now=1000;
    long order;
    boolean reject;
    final List<Task> tasks = new ArrayList<>();
    @Override public void checkOwner() {
      check(Thread.currentThread()==owner,"wrong owner");
    }
    @Override public long uptimeMillis() { return now; }
    @Override public boolean postDelayed(Runnable r,long delay) {
      if (reject) return false;
      check(delay>=0,"negative delay");
      tasks.add(new Task(r,now+delay,++order));
      return true;
    }
    @Override public void remove(Runnable r) { tasks.removeIf(t -> t.action==r); }
    void advance(long to) {
      check(to>=now,"clock went backwards");
      int steps=0;
      while (true) {
        Task next=tasks.stream().filter(t -> t.at<=to)
            .min(Comparator.comparingLong((Task t)->t.at).thenComparingLong(t->t.order))
            .orElse(null);
        if (next==null) break;
        check(++steps<10000,"unexpected periodic polling");
        tasks.remove(next);
        now=Math.max(now,next.at);
        next.action.run();
      }
      now=Math.max(now,to);
    }
    void ready() { advance(now); }
  }
  static final class Fixture {
    final Loop loop=new Loop();
    final List<String> encoded=new ArrayList<>();
    final List<String> errors=new ArrayList<>();
    Runnable encodeHook;
    boolean throwEncode;
    byte[] override;
    final LatestFramePump<Frame> pump;
    Fixture() { this("epoch-A",700); }
    Fixture(String epoch,long interval) {
      pump=new LatestFramePump<>(epoch,interval,loop,f->{
        check(f.closed==0,"encoding closed frame");
        encoded.add(f.text);
        if (encodeHook!=null) encodeHook.run();
        if (throwEncode) throw new IllegalStateException("encode fault");
        return override==null?f.text.getBytes(StandardCharsets.UTF_8):override;
      },(code,error)->errors.add(code));
    }
    Frame offer(String name) { Frame f=new Frame(name); pump.offer(f,123456789L); return f; }
    String latest() {
      LatestFramePump.Snapshot s=pump.peek();
      return s==null?null:new String(s.copyJpeg(),StandardCharsets.UTF_8);
    }
    void first() { offer("A"); loop.ready(); }
  }
  @Test public void identicalBytesRefreshMetadataWithoutAliasingEncoderOrExport() throws Exception {
    Fixture f = new Fixture();
    f.override = new byte[] { 65, 65 };
    f.first();
    LatestFramePump.Snapshot first = f.pump.peek();
    f.loop.advance(1400);
    f.offer("A2");
    f.pump.flush();
    LatestFramePump.Snapshot next = f.pump.peek();
    java.lang.reflect.Field jpeg = LatestFramePump.Snapshot.class.getDeclaredField("jpeg");
    jpeg.setAccessible(true);
    check(first != next && next.sequence == 2 && next.observedUptimeMillis == 1400,
        "a new image needs its own observation");
    check(jpeg.get(first) == jpeg.get(next), "duplicated immutable storage");
    next.copyJpeg()[1] = 66;
    f.override[1] = 67;
    f.offer("changed");
    f.pump.flush();
    check(first.copyJpeg()[1] == 65 && next.copyJpeg()[1] == 65, "mutable old JPEG");
    check(f.pump.peek().copyJpeg()[1] == 67, "changed bytes reused by identity");
  }

  @Test public void previewBorrowDoesNotConsumeOrFlushTheJpegTail() {
    Fixture f = new Fixture();
    f.first();
    f.loop.advance(1100);
    Frame b = f.offer("B");
    for (int i = 0; i < 4; i++) {
      String copy = f.pump.readPending((image, sequence, observed) -> {
        check(image.closed == 0 && sequence == 2 && observed == 1100, "wrong borrowed frame");
        return image.text;
      });
      check("B".equals(copy) && "A".equals(f.latest()), "read flushed JPEG");
    }
    f.loop.advance(1300);
    Frame c = f.offer("C");
    check(b.closed == 1 && c.closed == 0, "reader leaked an Image");
    check("C".equals(f.pump.readPending((image, seq, time) -> image.text)), "not latest");
    f.loop.advance(1700);
    check(c.closed == 1 && "C".equals(f.latest()) && f.encoded.size() == 2, "missed JPEG tail");
    check(f.pump.readPending((image, seq, time) -> image.text) == null, "borrowed after encoding");
  }

  @Test public void previewCannotBorrowFromAnInvalidatedSource() {
    Fixture f = new Fixture();
    Frame pending = f.offer("A");
    f.pump.invalidate();
    check(f.pump.readPending((image, seq, time) -> image.text) == null, "revoked source");
    f.pump.closeOnOwner();
    check(pending.closed == 1, "close did not release pending");
  }

  @Test public void latestFrameSchedulingAndInvalidation() {
    test("legacy-700ms-final-frame-loss-reproduced",()->{
      String cache=null;
      long last=0;
      for (long time:new long[]{1000,1100}) {
        String acquired=time==1000?"A":"B";
        if (time-last>=700) { last=time; cache=acquired; }
        // Both images are closed, with no pending frame and no trailing callback.
      }
      check("A".equals(cache),"legacy should reproduce stale A");
    });
    test("first-frame-no-unnecessary-delay",()->{
      Fixture f=new Fixture(); Frame a=f.offer("A"); f.loop.ready();
      check("A".equals(f.latest())&&a.closed==1,"first frame");
    });
    test("final-frame-published-after-screen-stops",()->{
      Fixture f=new Fixture(); f.first(); f.loop.advance(1100); Frame b=f.offer("B");
      f.loop.advance(10000);
      check("B".equals(f.latest())&&b.closed==1,"lost final frame");
      check(f.loop.tasks.isEmpty(),"idle timer remained");
    });
    test("latest-pending-replaces-old-and-closes-it",()->{
      Fixture f=new Fixture(); f.first(); f.loop.advance(1100);
      Frame b=f.offer("B"); Frame c=f.offer("C");
      check(b.closed==1&&c.closed==0,"ownership"); f.loop.advance(1700);
      check("C".equals(f.latest())&&c.closed==1,"not latest");
    });
    test("one-timer-not-one-per-frame",()->{
      Fixture f=new Fixture(); f.first(); f.loop.advance(1100);
      for(int n=0;n<1000;n++)f.offer("B"+n);
      check(f.loop.tasks.size()==1,"too many timers"); f.loop.advance(1700);
      check("B999".equals(f.latest()),"coalescing");
    });
    test("continuous-animation-does-not-postpone-deadline",()->{
      Fixture f=new Fixture(); f.first();
      for(int time=1010;time<=2500;time+=10) { f.loop.advance(time); f.offer("F"+time); }
      check(f.encoded.size()==3,"trailing debounce starved encoding");
      f.loop.advance(3100); check("F2500".equals(f.latest()),"animation tail");
    });
    test("explicit-read-flush-bypasses-throttle",()->{
      Fixture f=new Fixture(); f.first(); f.loop.advance(1100); Frame b=f.offer("B");
      f.pump.flush(); check("B".equals(f.latest())&&b.closed==1,"flush old");
      check(f.loop.tasks.isEmpty(),"flush left callback");
    });
    test("static-read-reuses-same-source-sequence",()->{
      Fixture f=new Fixture(); f.first(); long sequence=f.pump.peek().sequence;
      f.loop.advance(10000); f.pump.flush();
      check(f.pump.peek().sequence==sequence&&f.encoded.size()==1,"fabricated new frame");
    });
    test("no-frame-read-does-not-synthesize-image",()->{
      Fixture f=new Fixture(); f.pump.flush();
      check(f.pump.peek()==null&&f.loop.tasks.isEmpty(),"fake frame");
    });
    test("metadata-keeps-source-observation-and-encode-times-separate",()->{
      Fixture f=new Fixture(); f.first(); f.loop.advance(1100); f.offer("B");
      f.loop.advance(1700); LatestFramePump.Snapshot s=f.pump.peek();
      check(s.sequence==2&&s.observedUptimeMillis==1100&&s.encodedUptimeMillis==1700
          &&s.sourceTimestampNanos==123456789L,"timestamp conflation");
    });
    test("close-releases-held-image-and-cancels-tail",()->{
      Fixture f=new Fixture(); f.first(); f.loop.advance(1100); Frame b=f.offer("B");
      f.pump.closeOnOwner(); f.loop.advance(10000);
      check(b.closed==1&&f.pump.peek()==null&&f.encoded.size()==1,"closed resource retained");
    });
    test("repeated-close-is-idempotent",()->{
      Fixture f=new Fixture(); Frame a=f.offer("A");
      f.pump.closeOnOwner(); f.pump.closeOnOwner(); check(a.closed==1,"double close");
    });
    test("late-image-after-invalidation-is-closed",()->{
      Fixture f=new Fixture(); f.pump.invalidate(); Frame a=f.offer("late");
      check(a.closed==1&&f.loop.tasks.isEmpty()&&f.pump.peek()==null,"late image leaked");
    });
    test("invalidate-during-encoding-blocks-old-publication",()->{
      Fixture f=new Fixture(); f.encodeHook=()->f.pump.invalidate();
      Frame a=f.offer("A"); f.loop.ready(); check(a.closed==1&&f.pump.peek()==null,"old publish");
    });
    test("recreated-epoch-not-overwritten-by-old-encoder",()->{
      Fixture old=new Fixture("old",700), fresh=new Fixture("new",700);
      old.encodeHook=()->{ old.pump.invalidate(); fresh.offer("NEW"); fresh.loop.ready(); };
      old.offer("OLD"); old.loop.ready();
      check(old.pump.peek()==null&&"NEW".equals(fresh.latest())
          &&"new".equals(fresh.pump.peek().epoch),"epoch mix");
    });
    test("encode-exception-releases-image-and-records-error",()->{
      Fixture f=new Fixture(); f.throwEncode=true; Frame a=f.offer("A"); f.loop.ready();
      check(a.closed==1&&f.pump.peek()==null&&f.pump.failure()!=null,"failure lost");
      check(f.loop.tasks.isEmpty(),"failure busy loop");
    });
    test("failed-final-frame-not-silently-treated-as-old-success",()->{
      Fixture f=new Fixture(); f.first(); f.throwEncode=true; f.offer("B"); f.pump.flush();
      check("A".equals(f.latest())&&f.pump.failure()!=null
          &&f.pump.failure().sequence>f.pump.peek().sequence,"old-cache fallback would lie");
    });
    test("next-success-recovers-from-error",()->{
      Fixture f=new Fixture(); f.throwEncode=true; f.offer("A"); f.pump.flush();
      f.throwEncode=false; f.offer("B"); f.pump.flush();
      check(f.pump.failure()==null&&"B".equals(f.latest()),"failed recovery");
    });
    test("empty-jpeg-is-a-failure",()->{
      Fixture f=new Fixture(); f.override=new byte[0]; Frame a=f.offer("A"); f.pump.flush();
      check(a.closed==1&&f.pump.failure()!=null&&f.pump.peek()==null,"empty JPEG accepted");
    });
    test("scheduler-rejection-closes-pending-frame",()->{
      Fixture f=new Fixture(); f.loop.reject=true; Frame a=f.offer("A");
      check(a.closed==1&&f.pump.failure()!=null&&f.loop.tasks.isEmpty(),"rejection leak");
    });
    test("snapshot-bytes-are-immutable",()->{
      Fixture f=new Fixture(); f.override=new byte[]{65}; f.offer("A"); f.pump.flush();
      f.override[0]=66; byte[] copy=f.pump.peek().copyJpeg(); copy[0]=67;
      check("A".equals(f.latest()),"mutable snapshot");
    });
    test("release-exception-does-not-lose-replacement",()->{
      Fixture f=new Fixture(); f.first(); f.loop.advance(1100); Frame b=f.offer("B");
      b.badClose=true; f.offer("C"); f.loop.advance(1700);
      check("C".equals(f.latest())&&f.errors.contains("VD_FRAME_CLOSE_FAILED"),"close fault");
    });
    test("zero-interval-is-event-driven-not-recurring",()->{
      Fixture f=new Fixture("zero",0); f.offer("A"); f.loop.ready();
      f.offer("B"); f.loop.ready(); f.loop.advance(1000000);
      check("B".equals(f.latest())&&f.encoded.size()==2&&f.loop.tasks.isEmpty(),"zero poll");
    });
    test("invalid-options-are-rejected",()->{
      boolean rejected=false; try { new Fixture("bad",-1); }
      catch(IllegalArgumentException expected) { rejected=true; }
      check(rejected,"negative interval accepted");
    });
    test("tail-respects-last-explicit-flush-time",()->{
      Fixture f=new Fixture(); f.first(); f.loop.advance(1100); f.offer("B"); f.pump.flush();
      f.loop.advance(1200); f.offer("C"); f.loop.advance(1799);
      check("B".equals(f.latest()),"throttle ignored"); f.loop.advance(1800);
      check("C".equals(f.latest()),"new tail time wrong");
    });
    test("legacy-counter-callback-only-after-accepted-encode",()->{
      Loop loop=new Loop(); List<LatestFramePump.Snapshot> published=new ArrayList<>();
      LatestFramePump<Frame> pump=new LatestFramePump<>("callback",700,loop,
          f->f.text.getBytes(StandardCharsets.UTF_8),(code,error)->{},published::add);
      pump.offer(new Frame("A"),1); loop.ready();
      check(published.size()==1&&published.get(0).sequence==1,"missing publication");
      pump.invalidate(); pump.offer(new Frame("late"),2); loop.advance(10000);
      check(published.size()==1,"late publication counter"); pump.closeOnOwner();
    });
    test("owner-loop-contract-rejects-cross-thread-flush",()->{
      Fixture f=new Fixture(); final boolean[] rejected={false};
      Thread other=new Thread(()->{
        try { f.pump.flush(); } catch(AssertionError expected) { rejected[0]=true; }
      });
      other.start();
      try { other.join(2000); } catch(InterruptedException e) { throw new AssertionError(e); }
      check(!other.isAlive()&&rejected[0],"wrong-thread flush accepted");
    });
    test("publication-error-is-not-misreported-as-encode-error",()->{
      Loop loop=new Loop(); List<String> errors=new ArrayList<>();
      LatestFramePump<Frame> pump=new LatestFramePump<>("callback-error",700,loop,
          f->new byte[]{65},(code,error)->errors.add(code),
          snapshot->{throw new IllegalStateException("publish fault");});
      Frame a=new Frame("A"); pump.offer(a,1); loop.ready();
      check(a.closed==1&&pump.failure()!=null
          &&"VD_FRAME_PUBLISH_FAILED".equals(pump.failure().code),"publish failure lost");
      check(!errors.contains("VD_FRAME_ENCODE_FAILED"),"wrong diagnostic");
    });
    check(passed == 28, "unexpected regression count");
  }
}
