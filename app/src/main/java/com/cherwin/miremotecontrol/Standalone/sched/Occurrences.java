package com.cherwin.miremotecontrol.Standalone.sched;

import com.cherwin.miremotecontrol.Standalone.data.Rule;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 触发点计算：每周/仅一次、生效日期、跨午夜。 */
public final class Occurrences {
    public static class Occ {
        public final long at;
        public final Rule rule;
        public final int which; // 0=POINT/WINDOW_START, 1=WINDOW_END

        public Occ(long at, Rule rule, int which) {
            this.at = at;
            this.rule = rule;
            this.which = which;
        }
    }

    private static final SimpleDateFormat YMD = new SimpleDateFormat("yyyy-MM-dd", Locale.US);

    private Occurrences() {}

    public static String ymd(Calendar c) { return YMD.format(c.getTime()); }

    public static Calendar parseYmd(String s) {
        if (s == null) return null;
        try {
            Date d = YMD.parse(s);
            if (d == null) return null;
            Calendar c = Calendar.getInstance();
            c.setTime(d);
            c.set(Calendar.HOUR_OF_DAY, 0);
            c.set(Calendar.MINUTE, 0);
            c.set(Calendar.SECOND, 0);
            c.set(Calendar.MILLISECOND, 0);
            return c;
        } catch (Throwable t) {
            return null;
        }
    }

    public static long startOfDay(long time) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(time);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private static int daysBetween(long todayStart, Calendar later) {
        return (int) Math.round((later.getTimeInMillis() - todayStart) / 86400000.0);
    }

    public static List<Occ> upcoming(Rule r, long from, long to) {
        List<Occ> out = new ArrayList<>();
        if (r == null || !r.enabled) return out;
        Calendar base = Calendar.getInstance();
        base.setTimeInMillis(from);
        base.set(Calendar.HOUR_OF_DAY, 0);
        base.set(Calendar.MINUTE, 0);
        base.set(Calendar.SECOND, 0);
        base.set(Calendar.MILLISECOND, 0);
        for (int d = -2; d <= 6; d++) {
            Calendar day = (Calendar) base.clone();
            day.add(Calendar.DAY_OF_YEAR, d);
            if (!dayEnabled(r, day)) continue;
            if (r.kind == Rule.KIND_WINDOW) {
                addWindow(out, r, day, from, to);
            } else {
                long at = atMinute(day, r.atMin);
                if (at >= from && at <= to && r.action != null) out.add(new Occ(at, r, 0));
            }
        }
        Collections.sort(out, new Comparator<Occ>() {
            @Override public int compare(Occ a, Occ b) { return Long.compare(a.at, b.at); }
        });
        return out;
    }

    public static long next(Rule r, long now) {
        if (r == null || !r.enabled) return -1L;
        long best = -1L;
        if (r.repeatType == 1) {
            if (r.onceDate == null) return -1L;
            Calendar day = parseYmd(r.onceDate);
            if (day == null) return -1L;
            if (r.kind == Rule.KIND_WINDOW) {
                long s = atMinute(day, r.startMin);
                if (s > now && r.startAction != null) best = s;
                Calendar endDay = (Calendar) day.clone();
                if (r.endMin <= r.startMin) endDay.add(Calendar.DAY_OF_YEAR, 1);
                long e = atMinute(endDay, r.endMin);
                if (e > now && r.endAction != null && (best < 0 || e < best)) best = e;
            } else {
                long at = atMinute(day, r.atMin);
                if (at > now && r.action != null) best = at;
            }
            return best;
        }
        Calendar today = Calendar.getInstance();
        today.setTimeInMillis(now);
        today.set(Calendar.HOUR_OF_DAY, 0);
        today.set(Calendar.MINUTE, 0);
        today.set(Calendar.SECOND, 0);
        today.set(Calendar.MILLISECOND, 0);
        long todayMs = today.getTimeInMillis();
        int startOffset = 0;
        if (r.startDate != null) {
            Calendar sd = parseYmd(r.startDate);
            if (sd != null) startOffset = Math.max(0, daysBetween(todayMs, sd));
        }
        int endOffset = startOffset + 14;
        if (r.endDate != null) {
            Calendar ed = parseYmd(r.endDate);
            if (ed != null) {
                int eo = daysBetween(todayMs, ed);
                if (eo < 0 || eo < startOffset) return -1L;
                endOffset = Math.min(endOffset, eo);
            }
        }
        for (int d = -1; d <= endOffset; d++) {
            Calendar day = (Calendar) today.clone();
            day.add(Calendar.DAY_OF_YEAR, d);
            String dk = ymd(day);
            if (r.startDate != null && dk.compareTo(r.startDate) < 0) continue;
            if (r.endDate != null && dk.compareTo(r.endDate) > 0) continue;
            if (!dayMatches(r.days, day)) continue;
            if (r.kind == Rule.KIND_WINDOW) {
                long s = atMinute(day, r.startMin);
                if (s > now && r.startAction != null && (best < 0 || s < best)) best = s;
                Calendar endDay = (Calendar) day.clone();
                if (r.endMin <= r.startMin) endDay.add(Calendar.DAY_OF_YEAR, 1);
                long e = atMinute(endDay, r.endMin);
                if (e > now && r.endAction != null && (best < 0 || e < best)) best = e;
            } else {
                long at = atMinute(day, r.atMin);
                if (at > now && r.action != null && (best < 0 || at < best)) best = at;
            }
            if (best > 0 && d >= startOffset + 1) break;
        }
        return best;
    }

    private static void addWindow(List<Occ> out, Rule r, Calendar startDay, long from, long to) {
        long s = atMinute(startDay, r.startMin);
        Calendar endDay = (Calendar) startDay.clone();
        if (r.endMin <= r.startMin) endDay.add(Calendar.DAY_OF_YEAR, 1);
        long e = atMinute(endDay, r.endMin);
        if (s >= from && s <= to && r.startAction != null) out.add(new Occ(s, r, 0));
        if (e >= from && e <= to && r.endAction != null) out.add(new Occ(e, r, 1));
    }

    private static boolean dayEnabled(Rule r, Calendar day) {
        String dk = ymd(day);
        if (r.repeatType == 1) return r.onceDate != null && r.onceDate.equals(dk);
        if (r.startDate != null && dk.compareTo(r.startDate) < 0) return false;
        if (r.endDate != null && dk.compareTo(r.endDate) > 0) return false;
        return dayMatches(r.days, day);
    }

    private static boolean dayMatches(int days, Calendar day) {
        int idx = (day.get(Calendar.DAY_OF_WEEK) + 5) % 7;
        return (days & (1 << idx)) != 0;
    }

    private static long atMinute(Calendar day, int minuteOfDay) {
        int m = ((minuteOfDay % 1440) + 1440) % 1440;
        Calendar c = (Calendar) day.clone();
        c.set(Calendar.HOUR_OF_DAY, m / 60);
        c.set(Calendar.MINUTE, m % 60);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }
}
