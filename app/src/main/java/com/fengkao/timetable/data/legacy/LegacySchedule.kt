package com.fengkao.timetable.data.legacy

import android.content.Context
import com.fengkao.timetable.data.model.CachedSchedule
import com.fengkao.timetable.data.model.CourseBlock
import com.fengkao.timetable.data.model.PeriodTime
import com.fengkao.timetable.data.model.StudentInfo
import com.fengkao.timetable.data.model.defaultPeriodTimes
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/**
 * 旧版「我的课表」数据桥接。
 *
 * 旧课表把教务数据写在 SharedPreferences("kebiao_prefs") 的 kb_data（JSON），
 * 作息在 kb_sections。这里把它转成 youwu 的 CachedSchedule + 作息，供新首页直接使用。
 */
object LegacySchedule {
    const val PREF = "kebiao_prefs"
    const val KEY_DATA = "kb_data"
    const val KEY_SECTIONS = "kb_sections"

    /** 旧课表锚点：第 9 周 = 2026-10-26 → 第 1 周周一 = 2026-08-31，共 19 周 */
    val TERM_START: LocalDate = LocalDate.of(2026, 8, 31)
    const val TOTAL_WEEKS = 19
    const val TERM_XNM = 2026
    const val TERM_NO = 1

    data class Imported(
        val schedule: CachedSchedule,
        val termStart: LocalDate,
        val termWeeks: Int,
        val sections: List<PeriodTime>,
        val raw: String,
    )

    fun read(context: Context): Imported? {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_DATA, null)?.takeIf { it.isNotBlank() } ?: return null
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val coursesArr = root.optJSONArray("courses") ?: JSONArray()
        if (coursesArr.length() == 0) return null

        val courses = ArrayList<CourseBlock>(coursesArr.length())
        for (i in 0 until coursesArr.length()) {
            val c = coursesArr.optJSONObject(i) ?: continue
            val weeks = ArrayList<Int>()
            c.optJSONArray("weeks")?.let { wa ->
                for (j in 0 until wa.length()) {
                    val w = wa.optInt(j, 0)
                    if (w > 0) weeks += w
                }
            }
            courses += CourseBlock(
                name = c.optString("name").trim(),
                place = c.optString("room").trim(),
                teacher = c.optString("teacher").trim(),
                campus = c.optString("campus").trim(),
                dayOfWeek = c.optInt("day", 1).coerceIn(1, 7),
                startPeriod = c.optInt("p1", 1).coerceAtLeast(1),
                endPeriod = c.optInt("p2", c.optInt("p1", 1)).coerceAtLeast(1),
                weeks = weeks,
                weeksText = c.optString("weeksText"),
                className = "",
                isCustom = false,
            )
        }
        if (courses.isEmpty()) return null

        val st = root.optJSONObject("student") ?: JSONObject()
        val student = StudentInfo(
            name = st.optString("name"),
            studentId = st.optString("sid"),
            className = st.optString("cls"),
            department = st.optString("college"),
            major = st.optString("major"),
            grade = st.optString("year"),
        )
        val schedule = CachedSchedule(
            xnm = TERM_XNM,
            term = TERM_NO,
            fetchedAt = root.optLong("fetchedAt", System.currentTimeMillis()),
            student = student,
            courses = courses,
        )
        return Imported(
            schedule = schedule,
            termStart = TERM_START,
            termWeeks = TOTAL_WEEKS,
            sections = readSections(prefs.getString(KEY_SECTIONS, null)),
            raw = raw,
        )
    }

    private fun readSections(raw: String?): List<PeriodTime> {
        if (raw.isNullOrBlank()) return defaultPeriodTimes()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return defaultPeriodTimes()
        if (arr.length() == 0) return defaultPeriodTimes()
        val out = ArrayList<PeriodTime>(arr.length())
        for (i in 0 until arr.length()) {
            val p = arr.optJSONArray(i) ?: continue
            val s = parseHm(p.optString(0, "")) ?: continue
            val e = parseHm(p.optString(1, "")) ?: continue
            out += PeriodTime(i + 1, s / 60, s % 60, e / 60, e % 60)
        }
        return if (out.isEmpty()) defaultPeriodTimes() else out
    }

    private fun parseHm(text: String): Int? {
        val parts = text.trim().split(":")
        if (parts.size < 2) return null
        val h = parts[0].trim().toIntOrNull() ?: return null
        val m = parts[1].trim().toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }
}