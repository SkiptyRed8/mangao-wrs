package com.mangao.wrs.service;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.springframework.stereotype.Component;

/**
 * Stops double orders from a double tap or a slow connection. The app sends a random requestId with
 * each order form; the same requestId again within 10 minutes gets the first order back instead of
 * saving a second one. Requests without a requestId are saved as before.
 */
@Component
public class Repeats {
  private static final long KEEP_MS = 10 * 60 * 1000L;

  private record Done(long id, long until) {}

  public record Result(long id, boolean repeat) {}

  private final Map<String, Done> done = new ConcurrentHashMap<>();
  private final Map<String, Object> locks = new ConcurrentHashMap<>();

  /** Runs save once per key. key null (no requestId): always saves. */
  public Result once(String key, LongSupplier save) {
    if (key == null) return new Result(save.getAsLong(), false);
    Object lock = locks.computeIfAbsent(key, k -> new Object());
    synchronized (lock) {
      long now = System.currentTimeMillis();
      Done d = done.get(key);
      if (d != null && d.until() > now) return new Result(d.id(), true);
      long id = save.getAsLong();
      done.put(key, new Done(id, now + KEEP_MS));
      cleanUp(now);
      return new Result(id, false);
    }
  }

  /** "order:u12:3f9a..." from the requestId the app sent, or null when there is none or it is not valid. */
  public static String key(String kind, Object who, Object requestId) {
    if (!(requestId instanceof String s) || !s.matches("^[A-Za-z0-9-]{8,64}$")) return null;
    return kind + ":" + who + ":" + s;
  }

  private void cleanUp(long now) {
    if (done.size() < 500) return;
    for (Iterator<Map.Entry<String, Done>> it = done.entrySet().iterator(); it.hasNext(); ) {
      Map.Entry<String, Done> e = it.next();
      if (e.getValue().until() <= now) {
        it.remove();
        locks.remove(e.getKey());
      }
    }
  }
}
