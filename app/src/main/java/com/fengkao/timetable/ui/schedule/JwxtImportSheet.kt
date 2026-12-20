package com.fengkao.timetable.ui.schedule

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fengkao.timetable.data.legacy.LegacyJwxtSync
import com.fengkao.timetable.data.legacy.LegacySchool
import com.fengkao.timetable.ui.MainViewModel
import com.fengkao.timetable.ui.theme.AccentAmber
import com.fengkao.timetable.ui.theme.InkDark
import com.fengkao.timetable.ui.theme.InkMid
import com.fengkao.timetable.ui.theme.IsDark
import com.fengkao.timetable.ui.theme.SheetColor
import com.fengkao.timetable.ui.theme.SignalError
import com.fengkao.timetable.ui.theme.WellBg

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JwxtImportBottomSheet(
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()

    var school by remember { mutableStateOf(LegacyJwxtSync.savedSchool(context)) }
    var sid by remember { mutableStateOf(LegacyJwxtSync.savedSid(context)) }
    var pwd by remember { mutableStateOf(LegacyJwxtSync.savedPwd(context)) }
    var saveCred by remember { mutableStateOf(true) }
    var showPwd by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }

    val submit = {
        localError = null
        if (sid.isBlank() || pwd.isBlank()) {
            localError = "请输入学号和密码"
        } else {
            viewModel.importLegacySchedule(
                school = school,
                sid = sid,
                pwd = pwd,
                saveCred = saveCred,
            ) { ok, msg ->
                if (ok) {
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    onDismiss()
                } else {
                    localError = msg
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!state.syncing) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SheetColor,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(AccentAmber.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Outlined.School,
                        contentDescription = null,
                        tint = AccentAmber,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        "导入教务课表",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = InkDark,
                    )
                    Text(
                        "导入后自动同步到「今日」与「课表」",
                        fontSize = 12.sp,
                        color = InkMid,
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // 学校选择胶囊
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                LegacySchool.entries.forEach { item ->
                    val selected = school == item
                    val bg = if (selected) AccentAmber.copy(alpha = if (IsDark) 0.22f else 0.14f) else WellBg
                    val border = if (selected) AccentAmber else Color.Transparent
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(bg)
                            .border(1.dp, border, RoundedCornerShape(14.dp))
                            .clickable(enabled = !state.syncing) {
                                school = item
                                localError = null
                            }
                            .padding(vertical = 11.dp, horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = item.shortName,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) AccentAmber else InkDark,
                            maxLines = 1,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            val fieldColors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = AccentAmber,
                unfocusedBorderColor = InkMid.copy(alpha = 0.25f),
                focusedTextColor = InkDark,
                unfocusedTextColor = InkDark,
                cursorColor = AccentAmber,
            )

            OutlinedTextField(
                value = sid,
                onValueChange = { sid = it; localError = null },
                label = { Text("学号") },
                leadingIcon = { Icon(Icons.Outlined.Person, contentDescription = null, tint = InkMid) },
                singleLine = true,
                enabled = !state.syncing,
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Next,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(10.dp))

            OutlinedTextField(
                value = pwd,
                onValueChange = { pwd = it; localError = null },
                label = { Text("教务密码") },
                leadingIcon = { Icon(Icons.Outlined.Lock, contentDescription = null, tint = InkMid) },
                trailingIcon = {
                    IconButton(onClick = { showPwd = !showPwd }) {
                        Icon(
                            if (showPwd) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = if (showPwd) "隐藏密码" else "显示密码",
                            tint = InkMid,
                        )
                    }
                },
                singleLine = true,
                enabled = !state.syncing,
                visualTransformation = if (showPwd) VisualTransformation.None else PasswordVisualTransformation(),
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(8.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = !state.syncing) { saveCred = !saveCred }
                    .padding(vertical = 2.dp),
            ) {
                Checkbox(
                    checked = saveCred,
                    onCheckedChange = { saveCred = it },
                    enabled = !state.syncing,
                    colors = CheckboxDefaults.colors(checkedColor = AccentAmber),
                )
                Text(
                    "加密保存账号密码，后续可一键刷新课表",
                    fontSize = 12.sp,
                    color = InkMid,
                )
            }

            localError?.let { err ->
                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(SignalError.copy(alpha = 0.12f))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text(err, fontSize = 12.sp, color = SignalError)
                }
            }

            Spacer(Modifier.height(14.dp))

            Button(
                onClick = submit,
                enabled = !state.syncing,
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AccentAmber,
                    contentColor = Color.White,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                if (state.syncing) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("正在登录并拉取课表…", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                } else {
                    Text("登录并导入课表", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
