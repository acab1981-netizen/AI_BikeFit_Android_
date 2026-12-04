package com.bikefit.ai.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.bikefit.ai.domain.advisor.BikeType
import com.bikefit.ai.domain.advisor.RideGoal
import com.bikefit.ai.domain.advisor.RiderBikeProfile

/** Минимальная форма для экспресс-замера. */
@Composable
fun ExpressStartScreen(
    initialProfile: RiderBikeProfile,
    initialRideGoal: RideGoal = RideGoal.BALANCED,
    onStart: (RiderBikeProfile, RideGoal) -> Unit,
    onBack: () -> Unit
) {
    var bikeType by remember { mutableStateOf(initialProfile.bikeType) }
    var rideGoal by remember { mutableStateOf(initialRideGoal) }
    var height by remember { mutableStateOf(initialProfile.heightMm.toString()) }
    var inseam by remember { mutableStateOf(initialProfile.inseamMm.toString()) }
    var error by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .navigationBarsPadding()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Экспресс-байкфит", style = MaterialTheme.typography.headlineSmall)
        OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
            Text("← Назад к выбору режима")
        }
        Text("Укажите минимум, затем займите боковую позу и снимите один бок за 10 секунд.")

        Text("Тип велосипеда", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BikeType.entries.forEach { type ->
                FilterChip(
                    selected = bikeType == type,
                    onClick = { bikeType = type },
                    label = { Text(type.name) }
                )
            }
        }

        Text("Цель посадки", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = rideGoal == RideGoal.COMFORT, onClick = { rideGoal = RideGoal.COMFORT }, label = { Text("Комфорт") })
            FilterChip(selected = rideGoal == RideGoal.BALANCED, onClick = { rideGoal = RideGoal.BALANCED }, label = { Text("Баланс") })
            FilterChip(selected = rideGoal == RideGoal.AERO, onClick = { rideGoal = RideGoal.AERO }, label = { Text("Аэро") })
        }

        OutlinedTextField(
            value = height,
            onValueChange = { height = it },
            label = { Text("Рост, мм") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        OutlinedTextField(
            value = inseam,
            onValueChange = { inseam = it },
            label = { Text("Инсим, мм") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        // Тип велосипеда выбирается чипами; остальные параметры остаются доступны в полном режиме.

        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        Button(
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                val heightMm = height.toIntOrNull()
                val inseamMm = inseam.toIntOrNull()
                when {
                    heightMm == null || heightMm !in 1400..2100 -> error = "Рост: введите число 1400–2100 мм"
                    inseamMm == null || inseamMm !in 600..1050 -> error = "Инсим: введите число 600–1050 мм"
                    else -> {
                        error = null
                        onStart(
                            initialProfile.copy(
                                heightMm = heightMm,
                                inseamMm = inseamMm,
                                bikeType = bikeType,
                                crankLengthMm = initialProfile.crankLengthMm.takeIf { it in 160.0..175.0 } ?: 170.0,
                                frameStackMm = null,
                                frameReachMm = null,
                                stemLengthMm = initialProfile.stemLengthMm,
                                spacersHeightMm = initialProfile.spacersHeightMm,
                                torsoMm = null,
                                armMm = null,
                                stemAngleDeg = 0
                            ),
                            rideGoal
                        )
                    }
                }
            }
        ) { Text("Открыть камеру") }
    }
}
