package com.techgenius.tvoslauncher;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class VietnameseHolidayCalendar {

    private static final String ASSET_NAME = "vietnam-holidays.ics";
    private static final String TZ_ID = "Asia/Ho_Chi_Minh";
    private static final TimeZone VN_TZ = TimeZone.getTimeZone(TZ_ID);
    private static final Locale VI = Locale.forLanguageTag("vi-VN");
    private static final long DAY_MS = 86_400_000L;
    /** Popup hiển thị mọi sự kiện trong số tháng tới này. */
    private static final int UPCOMING_MONTHS = 12;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private VietnameseHolidayCalendar() {
    }

    private static int dp(Context c, float value) {
        return Math.max(1, Math.round(value * Ui.unit(c)));
    }

    private static final class Definition {
        String uid = "";
        String title = "";
        String description = "";
        String startValue = "";
        String startKey = "";
        String rrule = "";
    }

    private static final class ParsedDate {
        int year;
        int month;
        int day;
        int hour;
        int minute;
        int second;
        boolean allDay;
        long epochMs;
    }

    static final class Event {
        final String id;
        final String title;
        final String description;
        final long dayStartMs;

        Event(String id, String title, String description, long dayStartMs) {
            this.id = id;
            this.title = title;
            this.description = description;
            this.dayStartMs = dayStartMs;
        }

        /** Ngày âm lịch tương ứng (tính lại khi cần, chỉ dùng trên thẻ widget). */
        String lunarDate() {
            Calendar cal = Calendar.getInstance(VN_TZ);
            cal.setTimeInMillis(dayStartMs);
            LunarCalendar.LunarDate ld = LunarCalendar.solarToLunar(
                    cal.get(Calendar.DAY_OF_MONTH),
                    cal.get(Calendar.MONTH) + 1,
                    cal.get(Calendar.YEAR));
            if (ld.month == 1 && ld.day <= 3 && !ld.leap) {
                // Tết Nguyên Đán: ghi rõ ngày âm vì trùng dạng d/M với dương lịch
                return ld.day + "/" + ld.month + " ÂL";
            }
            if (ld.month == 3 && ld.day == 10 && !ld.leap) return "10/3 ÂL";
            if (ld.month == 8 && ld.day == 15 && !ld.leap) return "15/8 ÂL";
            return "";
        }
    }

    static View createWidgetCard(final MainActivity host) {
        final FrameLayout card = HomeDashboard.createBaseGlassCard(host, 0xFF60A5FA);
        LinearLayout column = new LinearLayout(host);
        column.setOrientation(LinearLayout.VERTICAL);

        LinearLayout headerRow = new LinearLayout(host);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView header = new TextView(host);
        header.setSingleLine(true);
        header.setEllipsize(TextUtils.TruncateAt.END);
        HomeDashboard.styleUnifiedWidgetHeader(host, null, header, "Ngày lễ Việt Nam");
        headerRow.addView(header, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView lunarBadge = new TextView(host);
        LunarCalendar.LunarDate todayLunar = LunarCalendar.today();
        lunarBadge.setText("ÂL " + todayLunar.day + "/" + todayLunar.month);
        lunarBadge.setTextColor(0x88FFFFFF);
        lunarBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        lunarBadge.setSingleLine(true);
        headerRow.addView(lunarBadge, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        column.addView(headerRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView nextTitle = new TextView(host);
        nextTitle.setTextColor(Color.WHITE);
        nextTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        nextTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        nextTitle.setSingleLine(true);
        nextTitle.setIncludeFontPadding(false);
        nextTitle.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleParams.topMargin = dp(host, 4);
        column.addView(nextTitle, titleParams);

        final TextView countdown = new TextView(host);
        countdown.setTextColor(0xB8FFFFFF);
        countdown.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
        countdown.setSingleLine(true);
        countdown.setIncludeFontPadding(false);
        column.addView(countdown);

        final LinearLayout compactList = new LinearLayout(host);
        compactList.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams compactParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        compactParams.topMargin = dp(host, 2);
        column.addView(compactList, compactParams);

        card.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        bindCard(host, nextTitle, countdown, compactList, Collections.<Event>emptyList());
        // Tính lại theo giờ hiện tại: lúc TV mới bật, đồng hồ có thể còn sai.
        final Runnable reload = () -> IO.execute(() -> {
            final List<Event> events = loadUpcoming(host.getApplicationContext());
            MAIN.post(() -> {
                if (host.isFinishing()) return;
                LunarCalendar.LunarDate now = LunarCalendar.today();
                lunarBadge.setText("ÂL " + now.day + "/" + now.month);
                bindCard(host, nextTitle, countdown, compactList, events);
            });
        });
        reload.run();
        HomeDashboard.registerCardRefresher(card, reload);

        card.setOnClickListener(v -> showModal(host));
        return card;
    }

    private static void bindCard(Context c, TextView nextTitle, TextView countdown,
                                 LinearLayout compactList, List<Event> events) {
        compactList.removeAllViews();
        if (events.isEmpty()) {
            nextTitle.setText("Chưa có dữ liệu ngày lễ");
            countdown.setText("");
            return;
        }
        Event first = events.get(0);
        nextTitle.setText(daysUntil(first.dayStartMs) == 0
                ? "Hôm nay: " + first.title : "Sắp tới: " + first.title);
        String lunarSuffix = first.lunarDate();
        countdown.setText("Còn " + daysUntil(first.dayStartMs) + " ngày  ·  "
                + formatDateFull(first.dayStartMs)
                + (lunarSuffix.isEmpty() ? "" : "  ·  " + lunarSuffix));

        List<OfficialHoliday> official = upcomingOfficialHolidays(4);
        for (int i = 0; i < official.size(); i++) {
            OfficialHoliday h = official.get(i);
            LinearLayout col = new LinearLayout(c);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);

            TextView date = new TextView(c);
            date.setText(formatDate(h.dayStartMs));
            date.setTextColor(0xCCFFD60A);
            date.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f);
            date.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            date.setGravity(Gravity.CENTER_HORIZONTAL);
            date.setSingleLine(true);
            date.setIncludeFontPadding(false);
            col.addView(date, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView name = new TextView(c);
            name.setText(h.title);
            name.setTextColor(0xCCFFFFFF);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 7.8f);
            name.setTypeface(Ui.font(c, "semibold"));
            name.setGravity(Gravity.CENTER_HORIZONTAL);
            name.setMaxLines(2);
            name.setIncludeFontPadding(false);
            name.setLineSpacing(0f, 0.95f);
            name.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(name, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout.LayoutParams colParams = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            compactList.addView(col, colParams);
        }
    }

    static void showModal(final MainActivity host) {
        final Dialog dialog = HomeDashboard.createNativeGlassDialog(host);
        final LinearLayout panel = HomeDashboard.createModalContainer(host, dp(host, 640));

        LinearLayout header = new LinearLayout(host);
        header.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(host);
        title.setText("NGÀY LỄ VIỆT NAM");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        title.setTypeface(Ui.font(host, "semibold"));
        header.addView(title);

        TextView today = new TextView(host);
        today.setText(currentDateLine());
        today.setTextColor(0xCFFFFFFF);
        today.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        LinearLayout.LayoutParams todayParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        todayParams.topMargin = dp(host, 3);
        header.addView(today, todayParams);
        panel.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final LinearLayout list = new LinearLayout(host);
        list.setOrientation(LinearLayout.VERTICAL);
        final ScrollView scroll = HomeDashboard.addModalScrollList(host, panel, list, 350, 12);

        HomeDashboard.presentNativeGlassDialog(host, dialog, panel);
        IO.execute(() -> {
            final List<Event> events = loadUpcoming(host.getApplicationContext());
            MAIN.post(() -> {
                list.removeAllViews();
                for (Event event : events) {
                    list.addView(createEventRow(host, event, scroll));
                }
                if (!events.isEmpty()) {
                    list.getChildAt(0).requestFocus();
                }
            });
        });
        dialog.setOnDismissListener(d -> HomeDashboard.clearActiveDialogRef(dialog));
    }

    private static View createEventRow(Context c, Event event, ScrollView scroll) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setFocusable(true);
        row.setClickable(true);
        row.setPadding(dp(c, 12), dp(c, 8), dp(c, 12), dp(c, 8));
        GradientDrawable background = new GradientDrawable();
        background.setCornerRadius(dp(c, 11));
        background.setColor(0x2CFFFFFF);
        row.setBackground(background);
        final TextView[] focusTexts = new TextView[4];
        row.setOnFocusChangeListener((v, focused) -> {
            background.setColor(focused ? 0xD9FFFFFF : 0x2CFFFFFF);
            if (focusTexts[0] != null) focusTexts[0].setTextColor(focused ? 0xFF9A6B00 : 0xFFFFE27A);
            if (focusTexts[1] != null) focusTexts[1].setTextColor(focused ? 0xFF111114 : Color.WHITE);
            if (focusTexts[2] != null) focusTexts[2].setTextColor(focused ? 0xFF3C4150 : 0xB8FFFFFF);
            if (focusTexts[3] != null) focusTexts[3].setTextColor(focused ? 0xFF111114 : 0xFFE2E8F0);
        });

        TextView date = new TextView(c);
        date.setText(formatDate(event.dayStartMs));
        date.setTextColor(0xFFFFE27A);
        date.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        date.setTypeface(Ui.font(c, "semibold"));
        focusTexts[0] = date;
        row.addView(date, new LinearLayout.LayoutParams(dp(c, 58), ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout text = new LinearLayout(c);
        text.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(c);
        name.setText(event.title);
        name.setTextColor(Color.WHITE);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        name.setTypeface(Ui.font(c, "semibold"));
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        focusTexts[1] = name;
        text.addView(name);
        if (!event.description.isEmpty()) {
            TextView description = new TextView(c);
            description.setText(event.description);
            description.setTextColor(0xB8FFFFFF);
            description.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
            description.setSingleLine(true);
            description.setEllipsize(TextUtils.TruncateAt.END);
            focusTexts[2] = description;
            text.addView(description);
        }
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView remaining = new TextView(c);
        remaining.setText("Còn " + daysUntil(event.dayStartMs) + " ngày");
        remaining.setTextColor(0xFFE2E8F0);
        remaining.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        remaining.setGravity(Gravity.END);
        remaining.setSingleLine(true);
        focusTexts[3] = remaining;
        row.addView(remaining, new LinearLayout.LayoutParams(dp(c, 82), ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowParams.bottomMargin = dp(c, 5);
        row.setLayoutParams(rowParams);
        return row;
    }

    /** Ngày nghỉ lễ chính thức: dòng trên ngày dương, dòng dưới tên hiển thị. */
    private static final class OfficialHoliday {
        final long dayStartMs;
        final String title;
        OfficialHoliday(long dayStartMs, String title) {
            this.dayStartMs = dayStartMs;
            this.title = title;
        }
    }

    /** Danh sách ngày nghỉ lễ chính thức tiếp theo (theo thời gian), tối đa {@code limit} ngày. */
    private static List<OfficialHoliday> upcomingOfficialHolidays(int limit) {
        List<OfficialHoliday> out = new ArrayList<>();
        Calendar cal = Calendar.getInstance(VN_TZ);
        cal.setTimeInMillis(todayStartMs());
        for (int i = 0; i < 400 && out.size() < limit; i++) {
            int dd = cal.get(Calendar.DAY_OF_MONTH);
            int mm = cal.get(Calendar.MONTH) + 1;
            int yy = cal.get(Calendar.YEAR);
            LunarCalendar.LunarDate ld = LunarCalendar.solarToLunar(dd, mm, yy);
            String title = officialHolidayTitle(dd, mm, ld);
            if (title != null) {
                out.add(new OfficialHoliday(dayStartMs(yy, mm, dd), title));
            }
            cal.add(Calendar.DAY_OF_MONTH, 1);
        }
        return out;
    }

    private static String officialHolidayTitle(int dd, int mm, LunarCalendar.LunarDate ld) {
        switch (mm * 100 + dd) {
            case 101: return "Tết Dương lịch";
            case 430: return "Giải phóng miền Nam";
            case 501: return "Quốc tế Lao động";
            case 902: return "Quốc khánh";
            default: break;
        }
        if (ld.leap) return null;
        switch (ld.month * 100 + ld.day) {
            case 101: return "Tết Nguyên Đán";
            case 310: return "Giỗ Tổ Hùng Vương";
            case 815: return "Tết Trung thu";
            default: return null;
        }
    }

    private static List<Event> loadUpcoming(Context c) {
        String body = readAsset(c);
        if (body.isEmpty()) return Collections.emptyList();
        long today = todayStartMs();
        long end = addMonths(today, UPCOMING_MONTHS);
        List<Definition> definitions = parseDefinitions(body);
        List<Event> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Definition definition : definitions) {
            expand(definition, today, end, result, seen);
        }
        Collections.sort(result, new Comparator<Event>() {
            @Override
            public int compare(Event a, Event b) {
                int byDate = Long.compare(a.dayStartMs, b.dayStartMs);
                return byDate != 0 ? byDate : a.title.compareTo(b.title);
            }
        });
        return result;
    }

    private static String readAsset(Context c) {
        StringBuilder body = new StringBuilder();
        try (InputStream input = c.getAssets().open(ASSET_NAME);
             BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null && body.length() < 1_000_000) {
                body.append(line).append('\n');
            }
        } catch (Throwable ignored) {
        }
        return body.toString();
    }

    private static List<Definition> parseDefinitions(String body) {
        String unfolded = body.replaceAll("\\r?\\n[ \\t]", "");
        String[] lines = unfolded.split("\\r?\\n");
        List<Definition> result = new ArrayList<>();
        Definition current = null;
        for (String raw : lines) {
            String line = raw.trim();
            if ("BEGIN:VEVENT".equalsIgnoreCase(line)) {
                current = new Definition();
            } else if ("END:VEVENT".equalsIgnoreCase(line)) {
                if (current != null && !current.title.isEmpty() && !current.startValue.isEmpty()) {
                    result.add(current);
                }
                current = null;
            } else if (current != null) {
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String key = line.substring(0, colon).toUpperCase(Locale.ROOT);
                String value = line.substring(colon + 1).trim();
                if (key.equals("UID")) current.uid = value;
                else if (key.equals("SUMMARY") || key.startsWith("SUMMARY;")) current.title = unescape(value);
                else if (key.equals("DESCRIPTION") || key.startsWith("DESCRIPTION;")) current.description = unescape(value);
                else if (key.equals("DTSTART") || key.startsWith("DTSTART;")) {
                    current.startKey = key;
                    current.startValue = value;
                } else if (key.equals("RRULE")) current.rrule = value;
            }
        }
        return result;
    }

    private static void expand(Definition definition, long from, long to,
                               List<Event> output, Set<String> seen) {
        ParsedDate base = parseDate(definition.startKey, definition.startValue);
        if (base == null) return;
        Map<String, String> rule = parseRule(definition.rrule);
        String frequency = rule.get("FREQ");
        if (!"YEARLY".equalsIgnoreCase(frequency)) {
            addOccurrence(definition, base, from, to, 0, output, seen);
            return;
        }

        int interval = parsePositiveInt(rule.get("INTERVAL"), 1);
        int countLimit = parsePositiveInt(rule.get("COUNT"), Integer.MAX_VALUE);
        long until = parseUntil(rule.get("UNTIL"), to);
        List<Integer> months = parseIntList(rule.get("BYMONTH"));
        List<Integer> days = parseIntList(rule.get("BYMONTHDAY"));
        if (months.isEmpty()) months.add(base.month);
        if (days.isEmpty()) days.add(base.day);

        int occurrence = 0;
        int firstYear = base.year;
        int lastYear = yearOf(to);
        for (int year = firstYear; year <= lastYear; year += interval) {
            for (int month : months) {
                for (int day : days) {
                    Calendar candidate = Calendar.getInstance(VN_TZ);
                    candidate.clear();
                    candidate.setLenient(false);
                    try {
                        candidate.set(year, month - 1, day, base.hour, base.minute, base.second);
                        long eventMs = candidate.getTimeInMillis();
                        if (occurrence < countLimit && eventMs <= until) {
                            ParsedDate date = new ParsedDate();
                            date.year = year;
                            date.month = month;
                            date.day = day;
                            date.hour = base.hour;
                            date.minute = base.minute;
                            date.second = base.second;
                            date.allDay = base.allDay;
                            date.epochMs = eventMs;
                            addOccurrence(definition, date, from, to, occurrence, output, seen);
                        }
                    } catch (IllegalArgumentException ignored) {
                    }
                    occurrence++;
                }
            }
        }
    }

    private static void addOccurrence(Definition definition, ParsedDate date, long from, long to,
                                      int occurrence, List<Event> output, Set<String> seen) {
        long dayStart = dayStartMs(date.year, date.month, date.day);
        if (dayStart < from || dayStart > to) return;
        String key = (definition.uid.isEmpty() ? definition.title : definition.uid) + "@" + date.year + "-" + date.month + "-" + date.day;
        if (!seen.add(key)) return;
        output.add(new Event(key, definition.title, definition.description, dayStart));
    }

    private static ParsedDate parseDate(String key, String value) {
        if (value == null || value.length() < 8) return null;
        String clean = value.trim();
        ParsedDate result = new ParsedDate();
        try {
            if (clean.length() == 8 && clean.indexOf('T') < 0) {
                result.allDay = true;
                result.year = Integer.parseInt(clean.substring(0, 4));
                result.month = Integer.parseInt(clean.substring(4, 6));
                result.day = Integer.parseInt(clean.substring(6, 8));
                result.epochMs = dayStartMs(result.year, result.month, result.day);
                return result;
            }
            boolean utc = clean.endsWith("Z");
            String valueWithoutZone = utc ? clean.substring(0, clean.length() - 1) : clean;
            SimpleDateFormat format = new SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US);
            if (utc) format.setTimeZone(TimeZone.getTimeZone("UTC"));
            else format.setTimeZone(VN_TZ);
            DateHolder holder = new DateHolder(format.parse(valueWithoutZone.substring(0, 15)).getTime());
            Calendar cal = Calendar.getInstance(utc ? TimeZone.getTimeZone("UTC") : VN_TZ);
            cal.setTimeInMillis(holder.epochMs);
            result.year = cal.get(Calendar.YEAR);
            result.month = cal.get(Calendar.MONTH) + 1;
            result.day = cal.get(Calendar.DAY_OF_MONTH);
            result.hour = cal.get(Calendar.HOUR_OF_DAY);
            result.minute = cal.get(Calendar.MINUTE);
            result.second = cal.get(Calendar.SECOND);
            result.epochMs = holder.epochMs;
            return result;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final class DateHolder {
        final long epochMs;
        DateHolder(long epochMs) { this.epochMs = epochMs; }
    }

    private static Map<String, String> parseRule(String raw) {
        Map<String, String> result = new HashMap<>();
        if (raw == null) return result;
        for (String part : raw.split(";")) {
            int equals = part.indexOf('=');
            if (equals > 0) result.put(part.substring(0, equals).toUpperCase(Locale.ROOT), part.substring(equals + 1));
        }
        return result;
    }

    private static List<Integer> parseIntList(String raw) {
        List<Integer> result = new ArrayList<>();
        if (raw == null) return result;
        for (String part : raw.split(",")) {
            try { result.add(Integer.parseInt(part.trim())); } catch (NumberFormatException ignored) { }
        }
        return result;
    }

    private static int parsePositiveInt(String raw, int fallback) {
        try {
            int value = Integer.parseInt(raw);
            return value > 0 ? value : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static long parseUntil(String raw, long fallback) {
        if (raw == null || raw.isEmpty()) return fallback;
        ParsedDate parsed = parseDate("UNTIL", raw);
        return parsed == null ? fallback : parsed.epochMs;
    }

    private static String unescape(String value) {
        return value.replace("\\n", " ").replace("\\,", ",").replace("\\;", ";").replace("\\\\", "\\").trim();
    }

    private static long todayStartMs() {
        Calendar cal = Calendar.getInstance(VN_TZ);
        return dayStartMs(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
    }

    private static long dayStartMs(int year, int month, int day) {
        Calendar cal = Calendar.getInstance(VN_TZ);
        cal.clear();
        cal.set(year, month - 1, day, 0, 0, 0);
        return cal.getTimeInMillis();
    }

    private static long addMonths(long source, int months) {
        Calendar cal = Calendar.getInstance(VN_TZ);
        cal.setTimeInMillis(source);
        cal.add(Calendar.MONTH, months);
        return cal.getTimeInMillis();
    }

    private static int yearOf(long source) {
        Calendar cal = Calendar.getInstance(VN_TZ);
        cal.setTimeInMillis(source);
        return cal.get(Calendar.YEAR);
    }

    private static int daysUntil(long eventMs) {
        return Math.max(0, (int) ((eventMs - todayStartMs()) / DAY_MS));
    }

    private static String formatDate(long epochMs) {
        return new SimpleDateFormat("dd/MM", VI).format(new java.util.Date(epochMs));
    }

    private static String formatDateFull(long epochMs) {
        return new SimpleDateFormat("dd/MM/yyyy", VI).format(new java.util.Date(epochMs));
    }

    private static String currentDateLine() {
        long today = todayStartMs();
        Calendar cal = Calendar.getInstance(VN_TZ);
        cal.setTimeInMillis(today);
        LunarCalendar.LunarDate lunar = LunarCalendar.solarToLunar(
                cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.YEAR));
        return new SimpleDateFormat("EEEE, dd/MM/yyyy", VI).format(new java.util.Date(today))
                + "  ·  Âm lịch: " + lunar.shortDayMonth();
    }
}
