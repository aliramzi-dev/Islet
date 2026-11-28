package com.islet.app;

/**
 * Pure-Java calendar math, independent of OS locale/region/ICU. Dates are Julian Day Numbers (int).
 * Jalali = the "jalaali" algorithm (Borkowski breaks). Gregorian = integer JDN math.
 * Mirrors the Windows C# implementation; run main() with a plain JDK for the self-test.
 */
public final class CalendarEngine {
    private CalendarEngine() {}

    private static final int[] BREAKS = {-61, 9, 38, 199, 426, 686, 756, 818, 1111, 1181, 1210, 1635, 2060, 2097, 2192, 2262, 2324, 2394, 2456, 3178};
    public static final String[] MONTHS_GREGORIAN = {"January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"};
    public static final String[] MONTHS_PERSIAN = {"Farvardin", "Ordibehesht", "Khordad", "Tir", "Mordad", "Shahrivar", "Mehr", "Aban", "Azar", "Dey", "Bahman", "Esfand"};
    /** Index 0 = Monday (JDN % 7 == 0 is a Monday). */
    public static final String[] WEEKDAYS = {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
    public static final int MON = 0, SAT = 5, SUN = 6;
    /** JDN of 1970-01-01. */
    public static final int EPOCH_JDN = 2440588;

    // ---------------- Gregorian ----------------

    public static int g2d(int gy, int gm, int gd) {
        int d = (gy + (gm - 8) / 6 + 100100) * 1461 / 4 + (153 * ((gm + 9) % 12) + 2) / 5 + gd - 34840408;
        return d - (gy + 100100 + (gm - 8) / 6) / 100 * 3 / 4 + 752;
    }

    public static int[] d2g(int jdn) {
        int j = 4 * jdn + 139361631;
        j = j + (4 * jdn + 183187720) / 146097 * 3 / 4 * 4 - 3908;
        int i = (j % 1461) / 4 * 5 + 308;
        int gd = (i % 153) / 5 + 1;
        int gm = (i / 153) % 12 + 1;
        int gy = j / 1461 - 100100 + (8 - gm) / 6;
        return new int[]{gy, gm, gd};
    }

    public static boolean isLeapGregorian(int y) { return (y % 4 == 0 && y % 100 != 0) || y % 400 == 0; }

    public static int monthLengthGregorian(int y, int m) {
        return m == 2 ? (isLeapGregorian(y) ? 29 : 28) : (m == 4 || m == 6 || m == 9 || m == 11) ? 30 : 31;
    }

    // ---------------- Jalali ----------------

    /** {leap (0 = leap year), gy, march (day in March of Farvardin 1)}. */
    private static int[] jalCal(int jy) {
        int bl = BREAKS.length, gy = jy + 621, leapJ = -14, jp = BREAKS[0], jump = 0;
        if (jy < jp || jy >= BREAKS[bl - 1]) throw new IllegalArgumentException("Jalali year out of range: " + jy);
        for (int i = 1; i < bl; i++) {
            int jm = BREAKS[i];
            jump = jm - jp;
            if (jy < jm) break;
            leapJ += jump / 33 * 8 + (jump % 33) / 4;
            jp = jm;
        }
        int n = jy - jp;
        leapJ += n / 33 * 8 + ((n % 33) + 3) / 4;
        if (jump % 33 == 4 && jump - n == 4) leapJ++;
        int leapG = gy / 4 - (gy / 100 + 1) * 3 / 4 - 150;
        int march = 20 + leapJ - leapG;
        if (jump - n < 6) n = n - jump + (jump + 4) / 33 * 33;
        int leap = (((n + 1) % 33) - 1) % 4;
        if (leap == -1) leap = 4;
        return new int[]{leap, gy, march};
    }

    public static boolean isLeapJalali(int jy) { return jalCal(jy)[0] == 0; }

    public static int monthLengthJalali(int jy, int jm) {
        return jm <= 6 ? 31 : jm <= 11 ? 30 : isLeapJalali(jy) ? 30 : 29;
    }

    public static boolean isValidJalali(int jy, int jm, int jd) {
        return jy >= -61 && jy <= 3177 && jm >= 1 && jm <= 12 && jd >= 1 && jd <= monthLengthJalali(jy, jm);
    }

    public static int j2d(int jy, int jm, int jd) {
        int[] r = jalCal(jy);
        return g2d(r[1], 3, r[2]) + (jm - 1) * 31 - jm / 7 * (jm - 7) + jd - 1;
    }

    public static int[] d2j(int jdn) {
        int gy = d2g(jdn)[0], jy = gy - 621;
        int[] r = jalCal(jy);
        int k = jdn - g2d(gy, 3, r[2]);
        if (k >= 0) {
            if (k <= 185) return new int[]{jy, 1 + k / 31, k % 31 + 1};
            k -= 186;
        } else {
            jy--;
            k += 179;
            if (r[0] == 1) k++;
        }
        return new int[]{jy, 7 + k / 30, k % 30 + 1};
    }

    // ---------------- system-neutral helpers (persian = Solar Hijri) ----------------

    public static int[] ymd(int jdn, boolean persian) { return persian ? d2j(jdn) : d2g(jdn); }

    public static int jdn(int y, int m, int d, boolean persian) { return persian ? j2d(y, m, d) : g2d(y, m, d); }

    public static int monthLength(int y, int m, boolean persian) {
        return persian ? monthLengthJalali(y, m) : monthLengthGregorian(y, m);
    }

    /** 0 = Monday .. 6 = Sunday. */
    public static int weekday(int jdn) { return jdn % 7; }

    public static String monthName(int m, boolean persian) { return (persian ? MONTHS_PERSIAN : MONTHS_GREGORIAN)[m - 1]; }

    /** "14 November 2026" / "23 Aban 1405", ASCII digits. */
    public static String format(int jdn, boolean persian) {
        int[] a = ymd(jdn, persian);
        return a[2] + " " + monthName(a[1], persian) + " " + a[0];
    }

    /** Short form without year: "14 Nov" / "23 Aban". */
    public static String formatShort(int jdn, boolean persian) {
        int[] a = ymd(jdn, persian);
        String m = monthName(a[1], persian);
        return a[2] + " " + (persian ? m : m.substring(0, 3));
    }

    /** Storage format: Gregorian ISO "2026-11-14". */
    public static String iso(int jdn) {
        int[] g = d2g(jdn);
        return pad4(g[0]) + "-" + pad2(g[1]) + "-" + pad2(g[2]);
    }

    /** Parses "yyyy-mm-dd"; returns -1 if malformed. */
    public static int parseIso(String s) {
        if (s == null || s.length() < 10 || s.charAt(4) != '-' || s.charAt(7) != '-') return -1;
        try {
            return g2d(Integer.parseInt(s.substring(0, 4)), Integer.parseInt(s.substring(5, 7)), Integer.parseInt(s.substring(8, 10)));
        } catch (NumberFormatException e) { return -1; }
    }

    public static String pad2(int v) { return v < 10 ? "0" + v : Integer.toString(v); }

    private static String pad4(int v) { String s = Integer.toString(v); while (s.length() < 4) s = "0" + s; return s; }

    // ---------------- self-test ----------------

    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    private static void jEq(int gy, int gm, int gd, int jy, int jm, int jd) {
        int[] j = d2j(g2d(gy, gm, gd));
        check(j[0] == jy && j[1] == jm && j[2] == jd, gy + "-" + gm + "-" + gd + " -> " + j[0] + "/" + j[1] + "/" + j[2]);
        check(j2d(jy, jm, jd) == g2d(gy, gm, gd), "reverse " + jy + "/" + jm + "/" + jd);
    }

    /** Throws AssertionError on any failure; returns the number of days round-tripped. */
    public static int selfTest() {
        jEq(2026, 11, 14, 1405, 8, 23);
        jEq(2025, 3, 21, 1404, 1, 1);
        jEq(2024, 3, 20, 1403, 1, 1);
        check(isValidJalali(1403, 12, 30), "1403/12/30 must be valid (leap)");
        check(!isValidJalali(1404, 12, 30), "1404/12/30 must be invalid");
        check(g2d(1970, 1, 1) == EPOCH_JDN, "epoch JDN");
        check(weekday(g2d(2026, 11, 14)) == SAT, "2026-11-14 is a Saturday");
        check(iso(g2d(2026, 11, 14)).equals("2026-11-14") && parseIso("2026-11-14") == g2d(2026, 11, 14), "iso");
        int n = 0;
        for (int jdn = g2d(1900, 1, 1), end = g2d(2100, 12, 31); jdn <= end; jdn++, n++) {
            int[] g = d2g(jdn);
            check(g2d(g[0], g[1], g[2]) == jdn, "gregorian round trip " + jdn);
            check(g[2] >= 1 && g[2] <= monthLengthGregorian(g[0], g[1]), "gregorian valid " + jdn);
            int[] j = d2j(jdn);
            check(isValidJalali(j[0], j[1], j[2]), "jalali valid " + jdn);
            check(j2d(j[0], j[1], j[2]) == jdn, "jalali round trip " + jdn);
        }
        return n;
    }

    public static void main(String[] args) {
        int n = selfTest();
        System.out.println("CalendarEngine self-test OK: 2026-11-14=1405/08/23, 2025-03-21=1404/01/01, 2024-03-20=1403/01/01, "
                + "1403/12/30 valid, 1404/12/30 invalid, " + n + " days round-tripped (1900-01-01..2100-12-31)");
    }
}
