package com.bikefit.ai.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bikefit.ai.billing.BillingManager
import com.bikefit.ai.domain.advisor.BikeType
import com.bikefit.ai.domain.advisor.FlexibilityLevel
import com.bikefit.ai.domain.advisor.RideGoal
import com.bikefit.ai.domain.advisor.RiderBikeProfile
import com.bikefit.ai.ui.ResponsiveScreen

/** Ввод антропометрии, типа велосипеда, цели посадки и параметров текущей посадки. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InputAndStartScreen(
    billing: BillingManager,
    initialProfile: RiderBikeProfile,
    initialRideGoal: RideGoal = RideGoal.BALANCED,
    onStart: (RiderBikeProfile, RideGoal) -> Unit,
    onHistory: () -> Unit,
    onBack: () -> Unit
) {
    var rideGoal by remember { mutableStateOf(initialRideGoal) }
    var height by remember { mutableStateOf(initialProfile.heightMm.toString()) }
    var inseam by remember { mutableStateOf(initialProfile.inseamMm.toString()) }
    var torso by remember { mutableStateOf(initialProfile.torsoMm?.toString().orEmpty()) }
    var arm by remember { mutableStateOf(initialProfile.armMm?.toString().orEmpty()) }
    var crank by remember { mutableStateOf(initialProfile.crankLengthMm.toString()) }
    var stack by remember { mutableStateOf(initialProfile.frameStackMm?.toString().orEmpty()) }
    var reach by remember { mutableStateOf(initialProfile.frameReachMm?.toString().orEmpty()) }
    var stem by remember { mutableStateOf(initialProfile.stemLengthMm.toString()) }
    var stemAngle by remember { mutableStateOf(initialProfile.stemAngleDeg.toString()) }
    var spacers by remember { mutableStateOf(initialProfile.spacersHeightMm.toString()) }
    var licenseKey by remember { mutableStateOf("") }
    var premium by remember { mutableStateOf(billing.isPremiumUnlocked()) }
    var expandedBike by remember { mutableStateOf(false) }
    var expandedFlex by remember { mutableStateOf(false) }
    var showInseamHelp by remember { mutableStateOf(false) }
    var geometryExpanded by remember { mutableStateOf(false) }
    val crankPresets = listOf("165", "170", "172.5", "175")
    var bikeType by remember { mutableStateOf(initialProfile.bikeType) }
    var flexibility by remember { mutableStateOf(initialProfile.flexibility) }
    var validationError by remember { mutableStateOf<String?>(null) }

    ResponsiveScreen(modifier = Modifier.fillMaxSize(), contentMaxWidth = 720.dp) { _ ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("AI BikeFit Assistant", style = MaterialTheme.typography.headlineMedium, maxLines = 1, softWrap = false)
            OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                Text("← Назад к выбору режима")
            }
            Text(
                "Введите параметры райдера и велосипеда. Диапазоны проверяются автоматически.",
                style = MaterialTheme.typography.bodyMedium
            )

            // Цель посадки: сдвигает норму наклона спины (COMFORT +4°, AERO -4°).
            Text("Цель посадки", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = rideGoal == RideGoal.COMFORT,
                    onClick = { rideGoal = RideGoal.COMFORT },
                    label = { Text("Комфорт / Дальняк") }
                )
                FilterChip(
                    selected = rideGoal == RideGoal.BALANCED,
                    onClick = { rideGoal = RideGoal.BALANCED },
                    label = { Text("Баланс") }
                )
                FilterChip(
                    selected = rideGoal == RideGoal.AERO,
                    onClick = { rideGoal = RideGoal.AERO },
                    label = { Text("Спорт / Аэро") }
                )
            }

            NumericField(height, { height = it }, "Рост, мм (1400–2100)")
            // Инсим + подсказка «?» как замерить.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.weight(1f)) {
                    NumericField(inseam, { inseam = it }, "Инсим, мм (600–1050)")
                }
                IconButton(onClick = { showInseamHelp = true }) {
                    Text("?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
            }
            if (showInseamHelp) {
                AlertDialog(
                    onDismissRequest = { showInseamHelp = false },
                    title = { Text("Как измерить инсим") },
                    text = {
                        Text("Встаньте спиной к стене без обуви, зажмите книгу между ног до упора и измерьте расстояние от пола до верхнего края книги.")
                    },
                    confirmButton = {
                        TextButton(onClick = { showInseamHelp = false }) { Text("Понятно") }
                    }
                )
            }

            ExposedDropdownMenuBox(
                expanded = expandedFlex,
                onExpandedChange = { expandedFlex = !expandedFlex }
            ) {
                OutlinedTextField(
                    value = flexibilityLabel(flexibility),
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Гибкость") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expandedFlex) },
                    modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable, true)
                )
                ExposedDropdownMenu(expanded = expandedFlex, onDismissRequest = { expandedFlex = false }) {
                    FlexibilityLevel.entries.forEach { level ->
                        DropdownMenuItem(
                            text = { Text(flexibilityLabel(level)) },
                            onClick = { flexibility = level; expandedFlex = false }
                        )
                    }
                }
            }

            ExposedDropdownMenuBox(
                expanded = expandedBike,
                onExpandedChange = { expandedBike = !expandedBike }
            ) {
                OutlinedTextField(
                    value = bikeTypeLabel(bikeType),
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Тип велосипеда") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expandedBike) },
                    modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable, true)
                )
                ExposedDropdownMenu(expanded = expandedBike, onDismissRequest = { expandedBike = false }) {
                    BikeType.entries.forEach { type ->
                        DropdownMenuItem(
                            text = { Text(bikeTypeLabel(type)) },
                            onClick = { bikeType = type; expandedBike = false }
                        )
                    }
                }
            }

            // Быстрый выбор длины шатунов + своё значение.
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                crankPresets.forEach { preset ->
                    FilterChip(
                        selected = crank == preset,
                        onClick = { crank = preset },
                        label = { Text("$preset мм") }
                    )
                }
                FilterChip(
                    selected = crank !in crankPresets,
                    onClick = { crank = "" },
                    label = { Text("Свот") }
                )
            }
            NumericField(crank, { crank = it }, "Длина шатунов, мм (160–175)")

            // Сворачиваемая секция опциональных параметров рамы и кокпита.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { geometryExpanded = !geometryExpanded }
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Дополнительные параметры рамы и кокпита (опционально)",
                    style = MaterialTheme.typography.titleSmall
                )
                Text(if (geometryExpanded) "▲" else "▼")
            }
            AnimatedVisibility(visible = geometryExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    NumericField(torso, { torso = it }, "Длина торса, мм (опц., 400–700)")
                    NumericField(arm, { arm = it }, "Длина рук, мм (опц., 500–850)")
                    NumericField(stack, { stack = it }, "Stack рамы, мм (опц., 480–640)")
                    NumericField(reach, { reach = it }, "Reach рамы, мм (опц., 350–430)")
                    NumericField(stem, { stem = it }, "Длина выноса, мм (60–140)")
                    NumericField(stemAngle, { stemAngle = it }, "Угол выноса, ° (−17…17)")
                    NumericField(spacers, { spacers = it }, "Кольца под выносом, мм (0–40)")
                }
            }

            validationError?.let { error ->
                Text(text = error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            Spacer(Modifier.height(4.dp))

            Button(
                onClick = {
                    val errors = buildList {
                        checkInt(height, 1400, 2100, "Рост")?.let(::add)
                        checkInt(inseam, 600, 1050, "Инсим")?.let(::add)
                        checkOptionalInt(torso, 400, 700, "Торс")?.let(::add)
                        checkOptionalInt(arm, 500, 850, "Руки")?.let(::add)
                        checkDouble(crank, 160.0, 175.0, "Шатуны")?.let(::add)
                        checkOptionalInt(stack, 480, 640, "Stack")?.let(::add)
                        checkOptionalInt(reach, 350, 430, "Reach")?.let(::add)
                        checkInt(stem, 60, 140, "Вынос")?.let(::add)
                        checkInt(stemAngle, -17, 17, "Угол выноса")?.let(::add)
                        checkInt(spacers, 0, 40, "Кольца")?.let(::add)
                    }
                    if (errors.isEmpty()) {
                        validationError = null
                        onStart(
                            RiderBikeProfile(
                                heightMm = height.toInt(),
                                inseamMm = inseam.toInt(),
                                torsoMm = torso.toIntOrNull(),
                                armMm = arm.toIntOrNull(),
                                flexibility = flexibility,
                                bikeType = bikeType,
                                crankLengthMm = crank.toDouble(),
                                frameStackMm = stack.toIntOrNull(),
                                frameReachMm = reach.toIntOrNull(),
                                stemLengthMm = stem.toInt(),
                                stemAngleDeg = stemAngle.toInt(),
                                spacersHeightMm = spacers.toInt()
                            ),
                            rideGoal
                        )
                    } else {
                        validationError = errors.joinToString("; ")
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Перейти к камере")
            }

            OutlinedButton(onClick = onHistory, modifier = Modifier.fillMaxWidth()) {
                Text("История замеров")
            }

            Spacer(Modifier.height(8.dp))
            Text("Монетизация (заглушка RuStore Pay)", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(
                value = licenseKey,
                onValueChange = { licenseKey = it },
                label = { Text("Ключ активации BIKEFIT-XXXX-XXXX") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { premium = billing.activateKey(licenseKey) }) {
                    Text("Активировать")
                }
                Text(
                    text = if (premium) "Премиум активен" else if (billing.isTrialAvailable()) "Доступен пробный замер" else "Пробный замер использован",
                    modifier = Modifier.align(Alignment.CenterVertically),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

private fun flexibilityLabel(level: FlexibilityLevel): String = when (level) {
    FlexibilityLevel.LOW -> "Низкая"
    FlexibilityLevel.MEDIUM -> "Средняя"
    FlexibilityLevel.HIGH -> "Высокая"
}

private fun bikeTypeLabel(type: BikeType): String = when (type) {
    BikeType.ROAD -> "Шоссе"
    BikeType.GRAVEL -> "Гравий"
    BikeType.MTB -> "MTB"
}

@Composable
private fun NumericField(value: String, onValueChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true
    )
}

private fun checkInt(value: String, min: Int, max: Int, name: String): String? {
    val number = value.toIntOrNull() ?: return "$name: enter a whole number"
    return if (number in min..max) null else "$name: range $min-$max"
}

private fun checkOptionalInt(value: String, min: Int, max: Int, name: String): String? {
    if (value.isBlank()) return null
    return checkInt(value, min, max, name)
}

private fun checkDouble(value: String, min: Double, max: Double, name: String): String? {
    val number = value.toDoubleOrNull() ?: return "$name: enter a number"
    return if (number in min..max) null else "$name: range ${min.toInt()}-${max.toInt()}"
}
