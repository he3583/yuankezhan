package com.fengkao.timetable.ui.schedule

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fengkao.timetable.data.model.CourseBlock
import com.fengkao.timetable.data.model.PeriodTime
import com.fengkao.timetable.ui.theme.AccentAmber
import com.fengkao.timetable.ui.theme.CoursePalette
import com.fengkao.timetable.ui.theme.EffectiveSkyTopIsDark
import com.fengkao.timetable.ui.theme.IsDark
import com.fengkao.timetable.ui.theme.MonoTabularStyle
import com.fengkao.timetable.ui.theme.NothingRed
import com.fengkao.timetable.ui.theme.SignalError
import com.fengkao.timetable.ui.theme.SkyAccent
import com.fengkao.timetable.ui.theme.SkyHairline
import com.fengkao.timetable.ui.theme.TabularStyle
import com.fengkao.timetable.ui.theme.axisInkSetForScreenY
import com.fengkao.timetable.ui.theme.paletteFor
import com.fengkao.timetable.ui.theme.weekHeaderInkSet
import java.time.LocalDate

private val DAY_CHARS = listOf("一", "二", "三", "四", "五", "六", "日")
private val MONTH_EN = listOf(
    "JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"
)

private val RowHeight = 68.dp
internal val ScheduleRowHeight = RowHeight
private val LeftColumnWidth = 44.dp
private val HeaderHeight = 52.dp
internal val ScheduleHeaderHeight = HeaderHeight
private val GridHorizontalPadding = 12.dp

private val GridLine: Color
    get() = if (EffectiveSkyTopIsDark || IsDark) Color(0x28FFFFFF) else Color(0x1E141416)

/**
 * 透明氛围课表网格（保留原版 12 色马卡龙色块）：
 * - 彻底去掉死白底板与生硬竖线，直接落在暖白冷雾画布上，滚动时马卡龙色块直接透射进悬浮液态玻璃底栏
 * - 横轴与网格共享左右 10dp 呼吸安全边，绝不贴屏幕边框
 * - 仅今日列铺极淡柔琥珀微光，当前/下一节课块右上角点亮柔琥珀圆点
 */
@Composable
fun ScheduleWeekHeader(
    weekStart: LocalDate,
    today: LocalDate?,
    showWeekend: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val shownDays = if (showWeekend) 1..7 else 1..5
    val headerInk = weekHeaderInkSet()
    val headerShadow = Shadow(color = headerInk.halo, offset = Offset.Zero, blurRadius = 6f)
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(HeaderHeight)
                .padding(horizontal = GridHorizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .width(LeftColumnWidth)
                    .fillMaxHeight(),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "${weekStart.monthValue}",
                        fontSize = 16.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = headerInk.primary,
                        style = TabularStyle.copy(shadow = headerShadow),
                    )
                    Text(
                        MONTH_EN[weekStart.monthValue - 1],
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        letterSpacing = 0.6.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = headerInk.secondary,
                        style = androidx.compose.ui.text.TextStyle(shadow = headerShadow),
                    )
                }
            }
            shownDays.forEach { day ->
                val date = weekStart.plusDays((day - 1).toLong())
                val isToday = today != null && today == date
                val dayColor = if (isToday) SkyAccent else headerInk.primary
                val dateColor = if (isToday) SkyAccent else headerInk.secondary
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            if (isToday) "今" else DAY_CHARS[day - 1],
                            fontSize = 13.sp,
                            lineHeight = 15.sp,
                            fontWeight = if (isToday) FontWeight.Bold else FontWeight.SemiBold,
                            color = dayColor,
                            style = androidx.compose.ui.text.TextStyle(shadow = headerShadow),
                        )
                        Text(
                            "${date.dayOfMonth}",
                            fontSize = 11.5.sp,
                            lineHeight = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = dateColor,
                            style = TabularStyle.copy(shadow = headerShadow),
                        )
                        Spacer(Modifier.height(2.dp))
                        Box(
                            Modifier
                                .size(4.dp)
                                .clip(CircleShape)
                                .background(if (isToday) SkyAccent else Color.Transparent)
                        )
                    }
                }
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = SkyHairline)
    }
}

@Composable
fun ScheduleGrid(
    weekCourses: List<CourseBlock>,
    weekStart: LocalDate,
    today: LocalDate?,
    periodTimes: List<PeriodTime>,
    paletteMap: Map<String, CoursePalette> = emptyMap(),
    showWeekend: Boolean = true,
    highlightCourseKey: String? = null,
    draft: GridDraft? = null,
    includeHeader: Boolean = true,
    scrollPxProvider: () -> Int = { 0 },
    onSlotClick: (ScheduleSlotGroup) -> Unit,
    onMoveCourse: ((CourseBlock, Int, Int, Int) -> Unit)? = null,
    onDeleteCourse: ((CourseBlock) -> Unit)? = null,
    onEmptyLongPress: ((Int, Int) -> Unit)? = null,
    deleteZoneBoundsProvider: (() -> Rect?)? = null,
    onDraggingChange: ((Boolean) -> Unit)? = null,
    onOverDeleteZoneChange: ((Boolean) -> Unit)? = null,
    onDragHintChange: ((String?) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val shownDays = if (showWeekend) 1..7 else 1..5
    val maxPeriod = maxOf(10, weekCourses.maxOfOrNull { it.endPeriod } ?: 10)
    val narrow = shownDays.last > 5
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val screenHeightPx = with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx().coerceAtLeast(1f) }
    val gridTopPx = with(density) { 172.dp.toPx() }
    val rowHeightPx = with(density) { RowHeight.toPx() }
    val dayGroups = remember(weekCourses) {
        weekCourses.groupBy { it.dayOfWeek }.mapValues { (_, list) -> groupDayConflicts(list) }
    }
    val gridLineColor = GridLine

    var columnsBounds by remember { mutableStateOf<Rect?>(null) }
    var draggingCourse by remember { mutableStateOf<CourseBlock?>(null) }
    var dragTargetSlot by remember { mutableStateOf<ArrangeSlot?>(null) }
    var overDeleteZone by remember { mutableStateOf(false) }

    fun finishDrag(commit: Boolean) {
        val course = draggingCourse
        val target = dragTargetSlot
        val shouldDelete = overDeleteZone
        draggingCourse = null
        dragTargetSlot = null
        overDeleteZone = false
        onDraggingChange?.invoke(false)
        onOverDeleteZoneChange?.invoke(false)
        onDragHintChange?.invoke(null)
        if (!commit || course == null) return
        if (shouldDelete) {
            onDeleteCourse?.invoke(course)
        } else if (target != null &&
            (target.day != course.dayOfWeek || target.start != course.startPeriod || target.end != course.endPeriod)
        ) {
            onMoveCourse?.invoke(course, target.day, target.start, target.end)
        }
    }

    Column(modifier) {
        if (includeHeader) {
            ScheduleWeekHeader(weekStart = weekStart, today = today, showWeekend = showWeekend)
        }

        // ---- 主体：纯净透明背景画布 + 单层 drawBehind 水平分隔线 + 独立纵轴（滑动零整表重组） ----
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = GridHorizontalPadding)
                .padding(top = 6.dp)
                .height(RowHeight * maxPeriod)
        ) {
            Row(Modifier.fillMaxSize()) {
                ScheduleTimeAxis(
                    maxPeriod = maxPeriod,
                    periodTimes = periodTimes,
                    gridTopPx = gridTopPx,
                    rowHeightPx = rowHeightPx,
                    screenHeightPx = screenHeightPx,
                    scrollPxProvider = scrollPxProvider,
                )

                Row(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .onGloballyPositioned { columnsBounds = it.boundsInRoot() }
                        .then(
                            if (draft == null && onEmptyLongPress != null) {
                                Modifier.pointerInput(shownDays, maxPeriod, rowHeightPx) {
                                    detectTapGestures(
                                        onLongPress = { pos ->
                                            val colW = size.width.toFloat() / shownDays.count()
                                            if (colW <= 0f) return@detectTapGestures
                                            val day = (pos.x / colW).toInt() + shownDays.first
                                            val period = (pos.y / rowHeightPx).toInt() + 1
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onEmptyLongPress(
                                                day.coerceIn(shownDays.first, shownDays.last),
                                                period.coerceIn(1, maxPeriod),
                                            )
                                        }
                                    )
                                }
                            } else Modifier
                        )
                        .drawWithCache {
                            val strokeW = 0.5.dp.toPx()
                            val ys = FloatArray(maxPeriod) { idx -> (idx + 1) * rowHeightPx - strokeW * 0.5f }
                            onDrawBehind {
                                for (y in ys) {
                                    drawLine(
                                        color = gridLineColor,
                                        start = Offset(0f, y),
                                        end = Offset(size.width, y),
                                        strokeWidth = strokeW,
                                    )
                                }
                            }
                        }
                ) {
                    shownDays.forEach { day ->
                        val date = weekStart.plusDays((day - 1).toLong())
                        val isToday = today != null && today == date
                        Box(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        ) {
                            dayGroups[day].orEmpty().forEach { group ->
                                val top = ((group.startPeriod - 1) * RowHeight.value).dp + 2.5.dp
                                val cardHeight =
                                    ((group.endPeriod - group.startPeriod + 1) * RowHeight.value).dp - 5.dp
                                val isHighlighted = isToday && highlightCourseKey != null &&
                                    group.courses.any { it.stableKey == highlightCourseKey }
                                val isBeingDragged = draggingCourse == group.primary
                                var cardRootPos by remember(group.primary.stableKey) { mutableStateOf(Offset.Zero) }
                                val dragMod = if (draft == null && onMoveCourse != null) {
                                    Modifier
                                        .onGloballyPositioned { cardRootPos = it.positionInRoot() }
                                        .pointerInput(group.primary, shownDays, maxPeriod, rowHeightPx) {
                                            val course = group.primary
                                            val duration = (course.endPeriod - course.startPeriod).coerceAtLeast(0)
                                            var curPointer = Offset.Zero
                                            detectDragGesturesAfterLongPress(
                                                onDragStart = { startOffset ->
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    curPointer = cardRootPos + startOffset
                                                    draggingCourse = course
                                                    dragTargetSlot = ArrangeSlot(
                                                        course.dayOfWeek,
                                                        course.startPeriod,
                                                        course.endPeriod,
                                                    )
                                                    overDeleteZone = false
                                                    onDraggingChange?.invoke(true)
                                                    onOverDeleteZoneChange?.invoke(false)
                                                    onDragHintChange?.invoke(
                                                        "拖动调整《${course.name}》· 拖到底部可删除"
                                                    )
                                                },
                                                onDrag = { change, dragAmount ->
                                                    change.consume()
                                                    curPointer += dragAmount
                                                    val delBounds = deleteZoneBoundsProvider?.invoke()
                                                    val inDelete = delBounds?.contains(curPointer) == true
                                                    if (inDelete) {
                                                        if (!overDeleteZone) {
                                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        }
                                                        overDeleteZone = true
                                                        onOverDeleteZoneChange?.invoke(true)
                                                        onDragHintChange?.invoke("松手删除《${course.name}》")
                                                    } else {
                                                        overDeleteZone = false
                                                        onOverDeleteZoneChange?.invoke(false)
                                                        val bounds = columnsBounds
                                                        if (bounds != null && bounds.width > 0f) {
                                                            val relX = (curPointer.x - bounds.left).coerceIn(0f, bounds.width - 1f)
                                                            val colW = bounds.width / shownDays.count()
                                                            val newDay = ((relX / colW).toInt() + shownDays.first)
                                                                .coerceIn(shownDays.first, shownDays.last)
                                                            val relY = (curPointer.y - bounds.top).coerceIn(0f, bounds.height - 1f)
                                                            val centerPeriod = (relY / rowHeightPx).toInt() + 1
                                                            val newStart = (centerPeriod - duration / 2)
                                                                .coerceIn(1, (maxPeriod - duration).coerceAtLeast(1))
                                                            val newEnd = (newStart + duration).coerceAtMost(maxPeriod)
                                                            val prevSlot = dragTargetSlot
                                                            val nextSlot = ArrangeSlot(newDay, newStart, newEnd)
                                                            if (prevSlot != nextSlot) {
                                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                dragTargetSlot = nextSlot
                                                            }
                                                            val span = if (newStart == newEnd) "${newStart}节" else "${newStart}-${newEnd}节"
                                                            onDragHintChange?.invoke(
                                                                "松手移至 周${DAY_CHARS[(newDay - 1).coerceIn(0, 6)]} $span"
                                                            )
                                                        }
                                                    }
                                                },
                                                onDragEnd = { finishDrag(commit = true) },
                                                onDragCancel = { finishDrag(commit = false) },
                                            )
                                        }
                                } else Modifier

                                CourseCard(
                                    group = group,
                                    narrow = narrow,
                                    highlighted = isHighlighted,
                                    paletteMap = paletteMap,
                                    modifier = Modifier
                                        .offset(y = top)
                                        .height(cardHeight)
                                        .padding(horizontal = 2.5.dp)
                                        .then(dragMod)
                                        .alpha(if (isBeingDragged) 0.30f else 1f),
                                    onClick = { onSlotClick(group) },
                                )
                            }
                            val activeDrag = draggingCourse
                            val targetSlot = dragTargetSlot
                            if (activeDrag != null && targetSlot != null && !overDeleteZone && targetSlot.day == day) {
                                val top = ((targetSlot.start - 1) * RowHeight.value).dp + 2.5.dp
                                val cardHeight =
                                    ((targetSlot.end - targetSlot.start + 1) * RowHeight.value).dp - 5.dp
                                val hasOtherConflict = dayGroups[day].orEmpty().any { g ->
                                    g.courses.any {
                                        it != activeDrag &&
                                            !(targetSlot.end < it.startPeriod || targetSlot.start > it.endPeriod)
                                    }
                                }
                                GhostCard(
                                    title = activeDrag.name,
                                    place = activeDrag.place,
                                    day = targetSlot.day,
                                    start = targetSlot.start,
                                    end = targetSlot.end,
                                    conflict = hasOtherConflict,
                                    active = true,
                                    narrow = narrow,
                                    modifier = Modifier
                                        .offset(y = top)
                                        .height(cardHeight)
                                        .padding(horizontal = 2.5.dp),
                                )
                            }
                            draft?.slots?.forEachIndexed { index, slot ->
                                if (slot.day != day) return@forEachIndexed
                                val top = ((slot.start - 1) * RowHeight.value).dp + 2.5.dp
                                val cardHeight =
                                    ((slot.end - slot.start + 1) * RowHeight.value).dp - 5.dp
                                GhostCard(
                                    title = draft.label.ifBlank { "新建课程" },
                                    place = draft.place,
                                    day = slot.day,
                                    start = slot.start,
                                    end = slot.end,
                                    conflict = index in draft.conflictIndexes,
                                    active = index == draft.activeIndex,
                                    narrow = narrow,
                                    modifier = Modifier
                                        .offset(y = top)
                                        .height(cardHeight)
                                        .padding(horizontal = 2.5.dp),
                                )
                            }
                        }
                    }
                }
            }

            // 画布排课手势层
            if (draft != null) {
                val density = LocalDensity.current
                val leftPx = with(density) { LeftColumnWidth.toPx() }
                val rowPx = with(density) { RowHeight.toPx() }
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(draft, rowPx, leftPx) {
                            fun hit(pos: Offset): Pair<Int, Int>? {
                                val x = pos.x - leftPx
                                if (x < 0f) return null
                                val colW = size.width - leftPx
                                if (colW <= 0f) return null
                                val day = (x / (colW / shownDays.count())).toInt() + 1
                                val period = (pos.y / rowPx).toInt() + 1
                                return day.coerceIn(shownDays.first, shownDays.last) to
                                    period.coerceIn(1, maxPeriod)
                            }

                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val at = hit(down.position) ?: return@awaitEachGesture
                                val y = down.position.y
                                val draftHit = draft.slots.indexOfFirst { s ->
                                    s.day == at.first &&
                                        y >= ((s.start - 1) * rowPx) && y < (s.end * rowPx)
                                }
                                val mode = when {
                                    draftHit < 0 -> ArrangeDragMode.NEW
                                    y - (draft.slots[draftHit].start - 1) * rowPx < rowPx * 0.45f ->
                                        ArrangeDragMode.TOP
                                    (draft.slots[draftHit].end * rowPx) - y < rowPx * 0.45f ->
                                        ArrangeDragMode.BOTTOM
                                    else -> ArrangeDragMode.MOVE
                                }
                                draft.onGesture(
                                    GridGesture.Down(
                                        at.first,
                                        at.second,
                                        draftHit.takeIf { it >= 0 },
                                        mode,
                                    )
                                )
                                var moved = false
                                drag(down.id) { change ->
                                    change.consume()
                                    hit(change.position)?.let {
                                        moved = true
                                        draft.onGesture(GridGesture.Drag(it.first, it.second))
                                    }
                                }
                                if (!moved && draftHit < 0) {
                                    draft.onGesture(
                                        GridGesture.Drag(at.first, (at.second + 1).coerceAtMost(maxPeriod))
                                    )
                                }
                                draft.onGesture(GridGesture.Up)
                            }
                        }
                )
            }
        }
    }
}

/** 独立节次时间轴：把 scrollPx 读取隔离在此非 inline Composable 内，彻底阻止滑动触发整张课表重组 */
@Composable
private fun ScheduleTimeAxis(
    maxPeriod: Int,
    periodTimes: List<PeriodTime>,
    gridTopPx: Float,
    rowHeightPx: Float,
    screenHeightPx: Float,
    scrollPxProvider: () -> Int,
) {
    // 把按像素触发的 scrollPx 读取量化为 12dp 桶（并仅在明暗极性区翻越时才产出新列表），
    // 消除竖向滚动每像素触发 12 节次重组与 Shadow 分配。
    val scrollBucket by remember(gridTopPx, rowHeightPx, screenHeightPx) {
        derivedStateOf { (scrollPxProvider() / 24).coerceAtLeast(0) }
    }
    Column(
        Modifier
            .width(LeftColumnWidth)
            .fillMaxHeight()
            .padding(end = 4.dp)
    ) {
        for (p in 1..maxPeriod) {
            val pt = periodTimes.getOrNull(p - 1)
            TimeAxisCell(
                period = p,
                startText = pt?.startText() ?: " ",
                endText = pt?.endText() ?: " ",
                isLightProvider = {
                    val approxScrollPx = scrollBucket * 24f
                    val rowCenterY = gridTopPx + (p - 0.5f) * rowHeightPx - approxScrollPx
                    com.fengkao.timetable.ui.theme.isLightBackdropAtScreenY(rowCenterY / screenHeightPx)
                },
                fractionY = (gridTopPx + (p - 0.5f) * rowHeightPx - scrollBucket * 24f) / screenHeightPx,
            )
        }
    }
}

@Composable
private fun TimeAxisCell(
    period: Int,
    startText: String,
    endText: String,
    isLightProvider: () -> Boolean,
    fractionY: Float,
) {
    val isLight by remember { derivedStateOf { isLightProvider() } }
    val axisInk = remember(isLight, com.fengkao.timetable.ui.theme.IsDark, com.fengkao.timetable.ui.theme.CurrentTheme, com.fengkao.timetable.ui.theme.HasCustomBackdrop) {
        axisInkSetForScreenY(fractionY)
    }
    val stylePrimary = remember(axisInk) {
        TabularStyle.copy(shadow = Shadow(color = axisInk.halo, offset = Offset.Zero, blurRadius = 6f))
    }
    val styleSecondary = stylePrimary
    Box(
        Modifier
            .fillMaxWidth()
            .height(RowHeight),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "$period",
                fontSize = 13.5.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = axisInk.primary,
                style = stylePrimary,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                startText,
                fontSize = 10.sp,
                lineHeight = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = axisInk.secondary,
                style = styleSecondary,
            )
            Text(
                endText,
                fontSize = 10.sp,
                lineHeight = 11.5.sp,
                fontWeight = FontWeight.Normal,
                color = axisInk.secondary.copy(alpha = 0.72f),
                style = styleSecondary,
            )
        }
    }
}

/** 排课草稿卡：琥珀半透描边，撞课转红 */
@Composable
private fun GhostCard(
    title: String,
    place: String,
    day: Int,
    start: Int,
    end: Int,
    conflict: Boolean,
    active: Boolean,
    narrow: Boolean,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(11.dp)
    val base = if (conflict) SignalError else SkyAccent
    val ink = if (conflict) SignalError else SkyAccent
    Column(
        modifier
            .fillMaxWidth()
            .alpha(if (active) 0.96f else 0.78f)
            .clip(shape)
            .background(base.copy(alpha = if (conflict) 0.16f else 0.14f))
            .border(
                width = if (active) 1.5.dp else 1.dp,
                color = ink.copy(alpha = if (active) 0.95f else 0.45f),
                shape = shape,
            )
            .padding(horizontal = 3.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            if (conflict) "撞课" else title,
            fontSize = if (narrow) 10.sp else 11.sp,
            lineHeight = if (narrow) 12.sp else 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Text(
            "周${DAY_CHARS[(day - 1).coerceIn(0, 6)]} $start-${end}节",
            fontSize = 9.5.sp,
            lineHeight = 11.sp,
            fontWeight = FontWeight.Medium,
            color = ink.copy(alpha = 0.85f),
            maxLines = 1,
        )
        Spacer(Modifier.weight(1f))
        if (place.isNotBlank()) {
            Text(
                place,
                fontSize = 9.5.sp,
                lineHeight = 11.sp,
                color = ink.copy(alpha = 0.8f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * 课程卡（浅色柔和马卡龙 + 深色低饱和暗哑卡片）：
 * - 存在时间冲突时：采用「实体叠卡 + 顶栏红点 ×N」样式——右下露出底层叠卡边，顶行独立显示红点与数量不压字，去掉刺眼四边红粗框
 * - 无冲突且为下一节/正在上的课程卡：点亮克制描边与右上角红点
 */
@Composable
private fun CourseCard(
    group: ScheduleSlotGroup,
    narrow: Boolean,
    highlighted: Boolean,
    paletteMap: Map<String, CoursePalette>,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val course = group.primary
    val conflicted = group.hasConflict
    val pal = paletteMap[course.name] ?: paletteFor(course.name)
    val shape = RoundedCornerShape(11.dp)
    val rimColor = when {
        conflicted -> if (IsDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.10f)
        highlighted -> if (IsDark) Color(0xFFF5F5F2) else Color(0xFF141416)
        else -> if (IsDark) pal.bar.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.65f)
    }
    val rimWidth = when {
        conflicted -> 0.9.dp
        highlighted -> 1.4.dp
        else -> 0.7.dp
    }

    Box(modifier.fillMaxWidth()) {
        if (conflicted) {
            val backFill = if (IsDark) Color(0xFF2D2024) else Color(0xFFF5E4E6)
            val backBorder = NothingRed.copy(alpha = if (IsDark) 0.34f else 0.28f)
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(start = 4.dp, top = 4.dp)
                    .clip(shape)
                    .background(backFill)
                    .border(0.8.dp, backBorder, shape)
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .then(if (conflicted) Modifier.padding(end = 3.dp, bottom = 4.dp) else Modifier)
                .clip(shape)
                .background(pal.container)
                .border(rimWidth, rimColor, shape)
                .clickable(onClick = onClick)
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 4.dp, vertical = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (conflicted) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(bottom = 3.dp),
                    ) {
                        Box(
                            Modifier
                                .size(5.5.dp)
                                .clip(CircleShape)
                                .background(NothingRed)
                        )
                        Text(
                            text = "×${group.courses.size}",
                            style = MonoTabularStyle.copy(
                                fontSize = 9.5.sp,
                                lineHeight = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = pal.title,
                            ),
                            maxLines = 1,
                        )
                    }
                }
                Text(
                    course.name,
                    fontSize = if (narrow) 10.5.sp else 12.sp,
                    lineHeight = if (narrow) 12.5.sp else 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = pal.title,
                    maxLines = if (conflicted) 2 else if (narrow) 3 else 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.weight(1f).heightIn(min = 2.dp))
                if (course.place.isNotBlank()) {
                    Text(
                        course.place,
                        fontSize = if (narrow) 9.5.sp else 10.5.sp,
                        lineHeight = if (narrow) 11.sp else 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = pal.body,
                        maxLines = if (conflicted) 2 else 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
                if (!conflicted && course.teacher.isNotBlank()) {
                    Text(
                        course.teacher,
                        fontSize = if (narrow) 9.sp else 10.sp,
                        lineHeight = if (narrow) 10.5.sp else 11.5.sp,
                        color = pal.body.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            if (!conflicted && highlighted) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 5.dp, end = 5.dp)
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(NothingRed)
                )
            }
        }
    }
}
