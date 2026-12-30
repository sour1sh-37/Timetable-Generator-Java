package com.sies.timetable.model;

import com.sies.timetable.config.SchoolConfig;

import java.util.*;

/**
 * Reusable configuration model for a standard-wide synchronized activity (e.g., Scouts &amp; Guides,
 * assemblies, clubs, or combined workshops). Every participating division attends on the exact
 * same day, start period, and duration, blocking regular theory and practical sessions during
 * the activity window.
 */
public class SynchronizedActivity {
    public static final String SYNTHETIC_TEACHER_PREFIX = "SYNC_";

    private final String id;
    private final String name;
    private final int standard;
    private final boolean allDivisions;
    private final List<String> participatingDivisions;
    private final int weeklyFrequency;
    private final int sessionDurationPeriods;
    private final List<Day> eligibleDays;
    private final List<Integer> eligibleStartPeriods;
    private final String instructorCode;
    private final Map<String, String> divisionInstructorMap;
    private final String facilityName;
    private final boolean mandatory;
    private final String linkedSubjectCode;

    public SynchronizedActivity(
            String id,
            String name,
            int standard,
            boolean allDivisions,
            List<String> participatingDivisions,
            int weeklyFrequency,
            int sessionDurationPeriods,
            List<Day> eligibleDays,
            List<Integer> eligibleStartPeriods,
            String instructorCode,
            Map<String, String> divisionInstructorMap,
            String facilityName,
            boolean mandatory
    ) {
        this(id, name, standard, allDivisions, participatingDivisions, weeklyFrequency,
                sessionDurationPeriods, eligibleDays, eligibleStartPeriods, instructorCode,
                divisionInstructorMap, facilityName, mandatory, null);
    }

    public SynchronizedActivity(
            String id,
            String name,
            int standard,
            boolean allDivisions,
            List<String> participatingDivisions,
            int weeklyFrequency,
            int sessionDurationPeriods,
            List<Day> eligibleDays,
            List<Integer> eligibleStartPeriods,
            String instructorCode,
            Map<String, String> divisionInstructorMap,
            String facilityName,
            boolean mandatory,
            String linkedSubjectCode
    ) {
        String cleanName = name != null ? name.trim() : "";
        if (cleanName.isEmpty()) {
            throw new IllegalArgumentException("Synchronized activity name cannot be blank.");
        }
        if (standard < 1 || standard > 12) {
            throw new IllegalArgumentException("Synchronized activity standard must be between 1 and 12 (received " + standard + ").");
        }
        if (weeklyFrequency < 1 || weeklyFrequency > 20) {
            throw new IllegalArgumentException("Synchronized activity weekly frequency must be between 1 and 20 (received " + weeklyFrequency + ").");
        }
        if (sessionDurationPeriods < 1 || sessionDurationPeriods > 6) {
            throw new IllegalArgumentException("Synchronized activity session duration must be between 1 and 6 periods (received " + sessionDurationPeriods + ").");
        }

        String rawId = (id != null && !id.isBlank()) ? id.trim() : slugify(cleanName + "_std" + standard);
        this.id = rawId;
        this.name = cleanName;
        this.standard = standard;
        this.allDivisions = allDivisions;

        List<String> cleanDivs = new ArrayList<>();
        if (participatingDivisions != null) {
            for (String d : participatingDivisions) {
                if (d != null && !d.isBlank()) {
                    String norm = d.trim();
                    if (cleanDivs.stream().noneMatch(e -> e.equalsIgnoreCase(norm))) {
                        cleanDivs.add(norm);
                    }
                }
            }
        }
        this.participatingDivisions = Collections.unmodifiableList(cleanDivs);
        this.weeklyFrequency = weeklyFrequency;
        this.sessionDurationPeriods = sessionDurationPeriods;

        List<Day> cleanDays = new ArrayList<>();
        if (eligibleDays != null) {
            for (Day d : eligibleDays) {
                if (d != null && !cleanDays.contains(d)) {
                    cleanDays.add(d);
                }
            }
        }
        this.eligibleDays = Collections.unmodifiableList(cleanDays);

        List<Integer> cleanStarts = new ArrayList<>();
        if (eligibleStartPeriods != null) {
            for (Integer p : eligibleStartPeriods) {
                if (p != null && p >= 1 && p <= 12 && !cleanStarts.contains(p)) {
                    cleanStarts.add(p);
                }
            }
        }
        Collections.sort(cleanStarts);
        this.eligibleStartPeriods = Collections.unmodifiableList(cleanStarts);

        this.instructorCode = (instructorCode != null && !instructorCode.isBlank())
                ? instructorCode.trim().toUpperCase()
                : null;

        Map<String, String> cleanMap = new LinkedHashMap<>();
        if (divisionInstructorMap != null) {
            for (Map.Entry<String, String> e : divisionInstructorMap.entrySet()) {
                if (e.getKey() != null && !e.getKey().isBlank() && e.getValue() != null && !e.getValue().isBlank()) {
                    cleanMap.put(e.getKey().trim().toUpperCase(), e.getValue().trim().toUpperCase());
                }
            }
        }
        this.divisionInstructorMap = Collections.unmodifiableMap(cleanMap);

        this.facilityName = (facilityName != null && !facilityName.isBlank()) ? facilityName.trim() : null;
        this.mandatory = mandatory;
        this.linkedSubjectCode = (linkedSubjectCode != null && !linkedSubjectCode.isBlank())
                ? linkedSubjectCode.trim().toUpperCase()
                : null;
    }

    public String getId() { return id; }
    public String getName() { return name; }
    public int getStandard() { return standard; }
    public boolean isAllDivisions() { return allDivisions; }
    public List<String> getParticipatingDivisions() { return participatingDivisions; }
    public int getWeeklyFrequency() { return weeklyFrequency; }
    public int getSessionDurationPeriods() { return sessionDurationPeriods; }
    public List<Day> getEligibleDays() { return eligibleDays; }
    public List<Integer> getEligibleStartPeriods() { return eligibleStartPeriods; }
    public String getInstructorCode() { return instructorCode; }
    public Map<String, String> getDivisionInstructorMap() { return divisionInstructorMap; }
    public String getFacilityName() { return facilityName; }
    public boolean isMandatory() { return mandatory; }
    public String getLinkedSubjectCode() { return linkedSubjectCode; }
    public boolean isLinkedToAllocation() { return linkedSubjectCode != null && !linkedSubjectCode.isBlank(); }

    public boolean matchesAllocation(TeachingAllocation alloc) {
        if (alloc == null || !isLinkedToAllocation() || alloc.getSchoolClass() == null || alloc.getSubject() == null) {
            return false;
        }
        if (!involvesClass(alloc.getSchoolClass())) {
            return false;
        }
        String norm = alloc.getSubject().getNormalizedName().toUpperCase().trim();
        String raw = alloc.getSubject().getName().toUpperCase().trim();
        return linkedSubjectCode.equals(norm) || linkedSubjectCode.equals(raw);
    }

    public boolean matchesSubject(Subject subj) {
        if (subj == null || !isLinkedToAllocation()) return false;
        String norm = subj.getNormalizedName().toUpperCase().trim();
        String raw = subj.getName().toUpperCase().trim();
        return linkedSubjectCode.equals(norm) || linkedSubjectCode.equals(raw);
    }

    public int getTotalPeriodsPerDivision() {
        return weeklyFrequency * sessionDurationPeriods;
    }

    public String getNormalizedFacility() {
        return facilityName != null ? facilityName.trim().toUpperCase() : null;
    }

    public Subject toSubject() {
        String norm = name.toUpperCase().trim();
        return new Subject(name, norm, SubjectCategory.ACTIVITY, false, false);
    }

    public Teacher createSyntheticTeacher() {
        String code = buildSyntheticTeacherCode(id);
        return new Teacher(code, name + " (Synchronized)", 0, 0, true);
    }

    public static String buildSyntheticTeacherCode(String activityId) {
        String clean = (activityId != null ? activityId : "ACTIVITY")
                .toUpperCase()
                .replaceAll("[^A-Z0-9]", "_");
        if (clean.length() > 16) clean = clean.substring(0, 16);
        return SYNTHETIC_TEACHER_PREFIX + clean;
    }

    public static boolean isSyntheticTeacherCode(String code) {
        return code != null && code.toUpperCase().startsWith(SYNTHETIC_TEACHER_PREFIX);
    }

    public List<SchoolClass> resolveParticipatingClasses(List<SchoolClass> allClasses) {
        if (allClasses == null || allClasses.isEmpty()) return Collections.emptyList();
        List<SchoolClass> matched = new ArrayList<>();
        for (SchoolClass sc : allClasses) {
            if (sc.getStandard() != standard) continue;
            if (allDivisions || matchesDivisionEntry(sc, participatingDivisions)) {
                matched.add(sc);
            }
        }
        return matched;
    }

    public boolean involvesClass(SchoolClass sc) {
        if (sc == null || sc.getStandard() != standard) return false;
        return allDivisions || matchesDivisionEntry(sc, participatingDivisions);
    }

    private static boolean matchesDivisionEntry(SchoolClass sc, List<String> entries) {
        if (entries == null || entries.isEmpty()) return false;
        for (String entry : entries) {
            if (entry == null) continue;
            String e = entry.trim();
            if (e.equalsIgnoreCase(sc.getCanonicalName())
                    || e.equalsIgnoreCase(sc.getDisplayName())
                    || e.equalsIgnoreCase(sc.getStandardDivisionName())
                    || e.equalsIgnoreCase(sc.getDivision())) {
                return true;
            }
        }
        return false;
    }

    public String resolveInstructorCodeForClass(SchoolClass sc) {
        if (sc != null && !divisionInstructorMap.isEmpty()) {
            String[] keys = {
                    sc.getCanonicalName().toUpperCase(),
                    sc.getStandardDivisionName().toUpperCase(),
                    sc.getDisplayName().toUpperCase(),
                    sc.getDivision().toUpperCase()
            };
            for (String k : keys) {
                if (divisionInstructorMap.containsKey(k)) {
                    return divisionInstructorMap.get(k);
                }
            }
        }
        return instructorCode;
    }

    public Set<String> getAllReferencedInstructorCodes(List<SchoolClass> participatingClasses) {
        Set<String> codes = new LinkedHashSet<>();
        if (participatingClasses != null && !participatingClasses.isEmpty()) {
            for (SchoolClass sc : participatingClasses) {
                String c = resolveInstructorCodeForClass(sc);
                if (c != null && !c.isBlank()) {
                    codes.add(c.toUpperCase());
                }
            }
        } else {
            if (instructorCode != null && !instructorCode.isBlank()) {
                codes.add(instructorCode.toUpperCase());
            }
            codes.addAll(divisionInstructorMap.values());
        }
        return codes;
    }

    public boolean isDayEligible(Day day) {
        return day != null && (eligibleDays.isEmpty() || eligibleDays.contains(day));
    }

    public boolean isStartPeriodValidOnDay(Day day, int startPeriod1Based, SchoolConfig config) {
        if (config == null || !isDayEligible(day)) return false;
        if (!config.getDays().contains(day)) return false;
        if (!eligibleStartPeriods.isEmpty() && !eligibleStartPeriods.contains(startPeriod1Based)) {
            return false;
        }
        int dailyPeriods = config.getDailyPeriods(day);
        int endPeriod = startPeriod1Based + sessionDurationPeriods - 1;
        if (startPeriod1Based < 1 || endPeriod > dailyPeriods) {
            return false;
        }
        if (config.isRecessEnabled(day)) {
            int recessP = config.getRecessAfterPeriod(day);
            if (recessP > 0 && recessP < dailyPeriods) {
                // Multi-period session must not cross recess break
                boolean crossesRecess = startPeriod1Based <= recessP && endPeriod > recessP;
                if (crossesRecess) return false;
            }
        }
        return true;
    }

    public List<int[]> getValidStartSlots(SchoolConfig config) {
        List<int[]> slots = new ArrayList<>();
        List<Day> days = config.getDays();
        for (int d = 0; d < days.size(); d++) {
            Day day = days.get(d);
            int pCount = config.getDailyPeriods(day);
            for (int p = 1; p <= pCount; p++) {
                if (isStartPeriodValidOnDay(day, p, config)) {
                    slots.add(new int[]{d, p}); // 1-indexed startPeriod
                }
            }
        }
        return slots;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", name);
        m.put("standard", standard);
        m.put("allDivisions", allDivisions);
        m.put("participatingDivisions", new ArrayList<>(participatingDivisions));
        m.put("weeklyFrequency", weeklyFrequency);
        m.put("sessionDurationPeriods", sessionDurationPeriods);
        m.put("eligibleDays", eligibleDays.stream().map(Enum::name).toList());
        m.put("eligibleStartPeriods", new ArrayList<>(eligibleStartPeriods));
        if (instructorCode != null) m.put("instructorCode", instructorCode);
        if (!divisionInstructorMap.isEmpty()) m.put("divisionInstructorMap", new LinkedHashMap<>(divisionInstructorMap));
        if (facilityName != null) m.put("facilityName", facilityName);
        if (linkedSubjectCode != null) m.put("linkedSubjectCode", linkedSubjectCode);
        m.put("mandatory", mandatory);
        return m;
    }

    @SuppressWarnings("unchecked")
    public static SynchronizedActivity fromMap(Map<?, ?> m) {
        if (m == null) throw new IllegalArgumentException("Synchronized activity entry cannot be null.");
        String id = getStr(m, "id", null);
        String name = getStr(m, "name", null);
        int standard = getInt(m, "standard", 0);
        boolean allDivs = m.containsKey("allDivisions")
                ? Boolean.parseBoolean(String.valueOf(m.get("allDivisions")))
                : (m.containsKey("all_divisions")
                    ? Boolean.parseBoolean(String.valueOf(m.get("all_divisions")))
                    : true);

        List<String> divs = new ArrayList<>();
        Object rawDivs = m.containsKey("participatingDivisions") ? m.get("participatingDivisions") : m.get("participating_divisions");
        if (rawDivs instanceof List<?> list) {
            for (Object o : list) if (o != null && !o.toString().isBlank()) divs.add(o.toString().trim());
        }

        int freq = getInt(m, "weeklyFrequency", getInt(m, "weekly_frequency", 1));
        int dur = getInt(m, "sessionDurationPeriods", getInt(m, "session_duration_periods", 1));

        List<Day> days = new ArrayList<>();
        Object rawDays = m.containsKey("eligibleDays") ? m.get("eligibleDays") : m.get("eligible_days");
        if (rawDays instanceof List<?> list) {
            for (Object o : list) {
                if (o != null && !o.toString().isBlank()) {
                    try {
                        days.add(Day.valueOf(o.toString().trim().toUpperCase()));
                    } catch (IllegalArgumentException ex) {
                        throw new IllegalArgumentException("Invalid eligible day '" + o + "' for activity '" + name + "'.");
                    }
                }
            }
        }

        List<Integer> starts = new ArrayList<>();
        Object rawStarts = m.containsKey("eligibleStartPeriods") ? m.get("eligibleStartPeriods") : m.get("eligible_start_periods");
        if (rawStarts instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Number n) {
                    starts.add(n.intValue());
                } else if (o != null && !o.toString().isBlank()) {
                    starts.add(Integer.parseInt(o.toString().trim()));
                }
            }
        }

        String instructor = getStr(m, "instructorCode", getStr(m, "instructor_code", null));

        Map<String, String> divInstMap = new LinkedHashMap<>();
        Object rawMap = m.containsKey("divisionInstructorMap") ? m.get("divisionInstructorMap") : m.get("division_instructor_map");
        if (rawMap instanceof Map<?, ?> rm) {
            for (Map.Entry<?, ?> e : rm.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && !e.getValue().toString().isBlank()) {
                    divInstMap.put(e.getKey().toString().trim().toUpperCase(), e.getValue().toString().trim().toUpperCase());
                }
            }
        }

        String facility = getStr(m, "facilityName", getStr(m, "facility_name", null));
        String linkedSubj = getStr(m, "linkedSubjectCode", getStr(m, "linked_subject_code", null));
        boolean mandatory = m.containsKey("mandatory")
                ? Boolean.parseBoolean(String.valueOf(m.get("mandatory")))
                : true;

        return new SynchronizedActivity(id, name, standard, allDivs, divs, freq, dur,
                days, starts, instructor, divInstMap, facility, mandatory, linkedSubj);
    }

    private static String getStr(Map<?, ?> m, String key, String fallback) {
        Object v = m.get(key);
        return (v != null && !v.toString().isBlank()) ? v.toString().trim() : fallback;
    }

    private static int getInt(Map<?, ?> m, String key, int fallback) {
        Object v = m.get(key);
        if (v instanceof Number n) {
            double dv = n.doubleValue();
            if (!Double.isFinite(dv) || Math.floor(dv) != dv) {
                throw new IllegalArgumentException(key + " must be a whole integer (received " + v + ").");
            }
            return n.intValue();
        }
        if (v != null && !v.toString().isBlank()) {
            return Integer.parseInt(v.toString().trim());
        }
        return fallback;
    }

    private static String slugify(String raw) {
        String s = raw.toLowerCase().replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        return s.isEmpty() ? "sync_activity" : s;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        SynchronizedActivity that = (SynchronizedActivity) o;
        return Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id);
    }

    @Override
    public String toString() {
        return name + " (Std " + standard + ", " + weeklyFrequency + "x" + sessionDurationPeriods + "p)";
    }
}
