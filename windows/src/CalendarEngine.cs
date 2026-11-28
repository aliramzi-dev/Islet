// Pure calendar math, no OS calendars / cultures / locale settings.
// Jalali <-> JDN is the "jalaali" algorithm (Borkowski breaks), same as jalaali-js; Android mirrors it in Java.
using System;
using System.Globalization;
using System.IO;

namespace Islet
{
    static class CalendarEngine
    {
        static readonly int[] Breaks = { -61, 9, 38, 199, 426, 686, 756, 818, 1111, 1181, 1210, 1635, 2060, 2097, 2192, 2262, 2324, 2394, 2456, 3178 };

        public static readonly string[] GregorianMonths = { "January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December" };
        public static readonly string[] PersianMonths = { "Farvardin", "Ordibehesht", "Khordad", "Tir", "Mordad", "Shahrivar", "Mehr", "Aban", "Azar", "Dey", "Bahman", "Esfand" };
        public static readonly string[] DayNames = { "Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday" };

        // C# '/' and '%' truncate toward zero, exactly like jalaali-js div/mod.
        public static int G2D(int gy, int gm, int gd)
        {
            int d = (gy + (gm - 8) / 6 + 100100) * 1461 / 4 + (153 * ((gm + 9) % 12) + 2) / 5 + gd - 34840408;
            return d - (gy + 100100 + (gm - 8) / 6) / 100 * 3 / 4 + 752;
        }

        public static void D2G(int jdn, out int gy, out int gm, out int gd)
        {
            int j = 4 * jdn + 139361631;
            j = j + (4 * jdn + 183187720) / 146097 * 3 / 4 * 4 - 3908;
            int i = (j % 1461) / 4 * 5 + 308;
            gd = (i % 153) / 5 + 1;
            gm = (i / 153) % 12 + 1;
            gy = j / 1461 - 100100 + (8 - gm) / 6;
        }

        static void JalCal(int jy, out int leap, out int gy, out int march)
        {
            int bl = Breaks.Length, leapJ = -14, jp = Breaks[0], jump = 0;
            gy = jy + 621;
            if (jy < jp || jy >= Breaks[bl - 1]) throw new ArgumentOutOfRangeException("jy", "Invalid Jalali year " + jy);
            for (int i = 1; i < bl; i++)
            {
                int jm = Breaks[i];
                jump = jm - jp;
                if (jy < jm) break;
                leapJ = leapJ + jump / 33 * 8 + (jump % 33) / 4;
                jp = jm;
            }
            int n = jy - jp;
            leapJ = leapJ + n / 33 * 8 + ((n % 33) + 3) / 4;
            if (jump % 33 == 4 && jump - n == 4) leapJ += 1;
            int leapG = gy / 4 - (gy / 100 + 1) * 3 / 4 - 150;
            march = 20 + leapJ - leapG;
            if (jump - n < 6) n = n - jump + (jump + 4) / 33 * 33;
            leap = (((n + 1) % 33) - 1) % 4;
            if (leap == -1) leap = 4;
        }

        public static int J2D(int jy, int jm, int jd)
        {
            int leap, gy, march;
            JalCal(jy, out leap, out gy, out march);
            return G2D(gy, 3, march) + (jm - 1) * 31 - jm / 7 * (jm - 7) + jd - 1;
        }

        public static void D2J(int jdn, out int jy, out int jm, out int jd)
        {
            int gy, gm, gd, leap, gy2, march;
            D2G(jdn, out gy, out gm, out gd);
            jy = gy - 621;
            JalCal(jy, out leap, out gy2, out march);
            int k = jdn - G2D(gy, 3, march);
            if (k >= 0)
            {
                if (k <= 185) { jm = 1 + k / 31; jd = k % 31 + 1; return; }
                k -= 186;
            }
            else
            {
                jy -= 1;
                k += 179;
                if (leap == 1) k += 1;
            }
            jm = 7 + k / 30;
            jd = k % 30 + 1;
        }

        public static bool IsLeapJ(int jy) { int leap, gy, march; JalCal(jy, out leap, out gy, out march); return leap == 0; }
        public static int JMonthLength(int jy, int jm) { return jm <= 6 ? 31 : jm <= 11 ? 30 : IsLeapJ(jy) ? 30 : 29; }
        public static bool IsValidJ(int jy, int jm, int jd)
        {
            return jy >= Breaks[0] && jy < Breaks[Breaks.Length - 1] && jm >= 1 && jm <= 12 && jd >= 1 && jd <= JMonthLength(jy, jm);
        }

        public static bool IsLeapG(int y) { return (y % 4 == 0 && y % 100 != 0) || y % 400 == 0; }
        public static int GMonthLength(int y, int m) { return m == 2 ? (IsLeapG(y) ? 29 : 28) : (m == 4 || m == 6 || m == 9 || m == 11) ? 30 : 31; }

        public static int DayOfWeek(int jdn) { return (jdn + 1) % 7; } // 0 = Sunday

        // Run with: Islet.exe --selftest   (exit code 0 = pass)
        public static int SelfTest(TextWriter o)
        {
            int fails = 0;
            Action<bool, string> check = (ok, what) => { o.WriteLine((ok ? "PASS " : "FAIL ") + what); if (!ok) fails++; };
            Func<int, int, int, string> j = (y, m, d) => { int a, b, c; D2J(G2D(y, m, d), out a, out b, out c); return a + "/" + b.ToString("00", CultureInfo.InvariantCulture) + "/" + c.ToString("00", CultureInfo.InvariantCulture); };
            check(j(2026, 11, 14) == "1405/08/23", "2026-11-14 -> 1405/08/23 (got " + j(2026, 11, 14) + ")");
            check(j(2025, 3, 21) == "1404/01/01", "2025-03-21 -> 1404/01/01 (got " + j(2025, 3, 21) + ")");
            check(j(2024, 3, 20) == "1403/01/01", "2024-03-20 -> 1403/01/01 (got " + j(2024, 3, 20) + ")");
            check(IsValidJ(1403, 12, 30), "1403/12/30 is valid (leap year)");
            check(!IsValidJ(1404, 12, 30), "1404/12/30 is invalid");
            check(DayOfWeek(G2D(2026, 11, 14)) == 6, "2026-11-14 is a Saturday");

            int start = G2D(1900, 1, 1), end = G2D(2100, 12, 31), bad = 0, n = 0;
            for (int d = start; d <= end; d++, n++)
            {
                int gy, gm, gd, jy, jm, jd;
                D2G(d, out gy, out gm, out gd);
                D2J(d, out jy, out jm, out jd);
                if (G2D(gy, gm, gd) != d || J2D(jy, jm, jd) != d || !IsValidJ(jy, jm, jd) || gd > GMonthLength(gy, gm)) bad++;
                if (d > start && DayOfWeek(d) != (DayOfWeek(d - 1) + 1) % 7) bad++;
            }
            check(bad == 0, "round-trip Gregorian/Jalali for every day 1900-01-01..2100-12-31 (" + n + " days, " + bad + " mismatches)");
            o.WriteLine(fails == 0 ? "ALL PASSED" : fails + " FAILED");
            return fails == 0 ? 0 : 1;
        }
    }

    // The app-facing calendar: current system (Gregorian default / Persian) + week start, all formatting invariant.
    static class Cal
    {
        public static bool Persian;
        public static int WeekStartSetting = -1; // -1 = automatic, else 0=Sun, 1=Mon, 6=Sat
        public static int WeekStart { get { return WeekStartSetting >= 0 ? WeekStartSetting : (Persian ? 6 : 1); } }

        static readonly CultureInfo Inv = CultureInfo.InvariantCulture;
        public static string N(int v) { return v.ToString(Inv); }
        public static string P2(int v) { return v.ToString("00", Inv); }

        public static int Jdn(DateTime d) { return CalendarEngine.G2D(d.Year, d.Month, d.Day); }
        public static DateTime FromJdn(int j) { int y, m, d; CalendarEngine.D2G(j, out y, out m, out d); return new DateTime(y, m, d); }

        public static void Ymd(DateTime d, out int y, out int m, out int day)
        {
            if (Persian) CalendarEngine.D2J(Jdn(d), out y, out m, out day);
            else { y = d.Year; m = d.Month; day = d.Day; }
        }
        public static DateTime Date(int y, int m, int d) { return FromJdn(Persian ? CalendarEngine.J2D(y, m, d) : CalendarEngine.G2D(y, m, d)); }
        public static int MonthLength(int y, int m) { return Persian ? CalendarEngine.JMonthLength(y, m) : CalendarEngine.GMonthLength(y, m); }
        public static string MonthName(int m) { return (Persian ? CalendarEngine.PersianMonths : CalendarEngine.GregorianMonths)[m - 1]; }
        static string MonthShort(int m) { var s = MonthName(m); return Persian ? s : s.Substring(0, 3); }

        public static string Short(DateTime d) { int y, m, dd; Ymd(d, out y, out m, out dd); return MonthShort(m) + " " + N(dd); }
        public static string Long(DateTime d) { int y, m, dd; Ymd(d, out y, out m, out dd); return MonthShort(m) + " " + N(dd) + ", " + N(y); }
        public static string Weekday(DateTime d) { return CalendarEngine.DayNames[CalendarEngine.DayOfWeek(Jdn(d))]; }
        public static string WeekdayShort(int dow) { return CalendarEngine.DayNames[dow].Substring(0, 2); }
        public static int Column(DateTime d) { return (CalendarEngine.DayOfWeek(Jdn(d)) - WeekStart + 7) % 7; }
        public static string Clock(DateTime d) { return P2(d.Hour) + ":" + P2(d.Minute); }

        public static string Iso(DateTime d) { return d.Year.ToString("0000", Inv) + "-" + P2(d.Month) + "-" + P2(d.Day); }
        public static DateTime? ParseIso(object o)
        {
            var s = o as string;
            if (s == null || s.Length < 10) return null;
            int y, m, d;
            if (!int.TryParse(s.Substring(0, 4), NumberStyles.None, Inv, out y) || s[4] != '-' ||
                !int.TryParse(s.Substring(5, 2), NumberStyles.None, Inv, out m) || s[7] != '-' ||
                !int.TryParse(s.Substring(8, 2), NumberStyles.None, Inv, out d)) return null;
            if (y < 1 || m < 1 || m > 12 || d < 1 || d > CalendarEngine.GMonthLength(y, m)) return null;
            return new DateTime(y, m, d);
        }

        static readonly DateTime Epoch = new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc);
        public static long NowMs() { return (long)(DateTime.UtcNow - Epoch).TotalMilliseconds; }
        public static DateTime Local(long ms) { return Epoch.AddMilliseconds(ms).ToLocalTime(); }
        public static long Ms(DateTime local) { return (long)(local.ToUniversalTime() - Epoch).TotalMilliseconds; }
    }
}
