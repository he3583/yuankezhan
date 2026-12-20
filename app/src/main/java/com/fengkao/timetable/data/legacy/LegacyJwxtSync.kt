package com.fengkao.timetable.data.legacy

import android.content.Context
import com.kebiao.app.CredStore
import com.kebiao.app.ZfClient
import com.kebiao.app.ZzrvtcClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class LegacySchool(val code: String, val label: String, val shortName: String) {
    SHANXI_ENERGY("zf", "陕西能源职业技术学院", "陕西能源"),
    ZHENGZHOU_RAIL("zz", "郑州铁路职业技术学院", "郑州铁大");

    companion object {
        fun fromCode(code: String?): LegacySchool =
            entries.firstOrNull { it.code == code } ?: SHANXI_ENERGY
    }
}

/**
 * 原生教务同步桥接：直接复用 :kebiao 的 ZfClient（陕西能源正方教务）与 ZzrvtcClient（郑州铁大），
 * 不再拉起旧版 WebView 界面，确保首页与周课表共用同一份数据。
 */
object LegacyJwxtSync {
    private const val KEY_SCHOOL = "kb_school"
    private const val DEFAULT_XNM = "2026"
    private const val DEFAULT_XQM = "3"

    fun savedSchool(context: Context): LegacySchool {
        val code = context.getSharedPreferences(LegacySchedule.PREF, Context.MODE_PRIVATE)
            .getString(KEY_SCHOOL, LegacySchool.SHANXI_ENERGY.code)
        return LegacySchool.fromCode(code)
    }

    fun savedSid(context: Context): String = CredStore.sid(context)
    fun savedPwd(context: Context): String = CredStore.pwd(context)
    fun hasSavedCred(context: Context): Boolean = CredStore.has(context)

    fun clearCred(context: Context) {
        CredStore.clear(context)
    }

    suspend fun refreshWithSavedCred(context: Context): Result<LegacySchedule.Imported> {
        val sid = savedSid(context)
        val pwd = savedPwd(context)
        if (sid.isBlank() || pwd.isBlank()) {
            return Result.failure(IllegalStateException("本地未保存教务账号密码，请先登录导入"))
        }
        return loginAndFetch(context, savedSchool(context), sid, pwd, saveCred = true)
    }

    suspend fun loginAndFetch(
        context: Context,
        school: LegacySchool,
        sid: String,
        pwd: String,
        saveCred: Boolean = true,
    ): Result<LegacySchedule.Imported> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanSid = sid.trim()
            val cleanPwd = pwd
            if (cleanSid.isBlank() || cleanPwd.isBlank()) {
                throw IllegalArgumentException("请输入学号和密码")
            }

            val dataJson: JSONObject = when (school) {
                LegacySchool.ZHENGZHOU_RAIL -> {
                    val zz = ZzrvtcClient()
                    zz.loginAndFetch(cleanSid, cleanPwd)
                }
                LegacySchool.SHANXI_ENERGY -> {
                    val zf = ZfClient()
                    zf.login(cleanSid, cleanPwd)
                    val raw = zf.fetchTimetable(DEFAULT_XNM, DEFAULT_XQM)
                    buildZfResult(raw)
                }
            }

            val prefs = context.getSharedPreferences(LegacySchedule.PREF, Context.MODE_PRIVATE)
            prefs.edit()
                .putString(LegacySchedule.KEY_DATA, dataJson.toString())
                .putString(KEY_SCHOOL, school.code)
                .apply()

            if (saveCred) {
                CredStore.save(context, cleanSid, cleanPwd)
            }

            LegacySchedule.read(context)
                ?: throw IllegalStateException("教务返回课表为空，请确认当前学期是否有课")
        }
    }

    private fun buildZfResult(raw: JSONObject): JSONObject {
        val out = JSONObject()
        val xsxx = raw.optJSONObject("xsxx")
        val student = JSONObject()
        if (xsxx != null) {
            student.put("name", xsxx.optString("XM", ""))
            student.put("sid", xsxx.optString("XH", xsxx.optString("XH_ID", "")))
            student.put("cls", xsxx.optString("BJMC", ""))
            student.put("major", xsxx.optString("ZYMC", ""))
            student.put("year", xsxx.optString("XNMC", ""))
            val xqmmc = xsxx.optString("XQMMC", "")
            student.put(
                "term",
                when (xqmmc) {
                    "1" -> "第一学期"
                    "2" -> "第二学期"
                    else -> ""
                },
            )
            student.put("xnm", xsxx.optString("XNM", ""))
            student.put("xqm", xsxx.optString("XQM", ""))
        }
        out.put("student", student)

        val kbList = raw.optJSONArray("kbList")
        val courses = JSONArray()
        var campus = ""
        if (kbList != null) {
            for (i in 0 until kbList.length()) {
                val c = kbList.getJSONObject(i)
                val o = JSONObject()
                o.put("name", c.optString("kcmc", "").trim())
                o.put("teacher", c.optString("xm", "").trim())
                o.put("room", c.optString("cdmc", "").trim())
                o.put("day", c.optInt("xqj", 1))
                val jc = ZfClient.parseJcs(c.optString("jcs", "1"))
                o.put("p1", jc[0])
                o.put("p2", jc[1])
                val zcd = c.optString("zcd", "")
                val wp = ZfClient.parseWeeksEx(zcd)
                val wa = JSONArray()
                for (w in wp.weeks) wa.put(w)
                o.put("weeks", wa)
                o.put("weeksText", zcd)
                o.put("wg", wp.guessed)
                val wz = JSONArray()
                for (u in wp.unknown) wz.put(u)
                o.put("wz", wz)
                o.put("tk", "1".equals(c.optString("jxbsftkbj", "")))
                o.put("jxb", c.optString("jxb_id", ""))
                val xqmc = c.optString("xqmc", "")
                o.put("campus", xqmc)
                o.put("kind", c.optString("kcxz", ""))
                o.put("credit", c.optString("xf", ""))
                o.put("exam", c.optString("khfsmc", ""))
                o.put("cat", c.optString("kclb", ""))
                if (campus.isEmpty()) campus = xqmc
                courses.put(o)
            }
        }
        out.put("courses", courses)
        if (campus.isNotEmpty()) student.put("campus", campus)
        out.put("fetchedAt", System.currentTimeMillis())
        return out
    }
}
