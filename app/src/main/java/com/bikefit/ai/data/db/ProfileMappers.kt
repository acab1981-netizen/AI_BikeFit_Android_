package com.bikefit.ai.data.db

import com.bikefit.ai.domain.advisor.BikeType
import com.bikefit.ai.domain.advisor.FlexibilityLevel
import com.bikefit.ai.domain.advisor.RiderBikeProfile

fun RiderBikeProfile.toEntity(): RiderProfileEntity = RiderProfileEntity(
    heightMm = heightMm,
    inseamMm = inseamMm,
    torsoMm = torsoMm,
    armMm = armMm,
    flexibility = flexibility.name,
    bikeType = bikeType.name,
    crankLengthMm = crankLengthMm,
    frameStackMm = frameStackMm,
    frameReachMm = frameReachMm,
    stemLengthMm = stemLengthMm,
    stemAngleDeg = stemAngleDeg,
    spacersHeightMm = spacersHeightMm
)

fun RiderProfileEntity.toProfile(): RiderBikeProfile = RiderBikeProfile(
    heightMm = heightMm,
    inseamMm = inseamMm,
    flexibility = runCatching { FlexibilityLevel.valueOf(flexibility) }.getOrDefault(FlexibilityLevel.MEDIUM),
    bikeType = runCatching { BikeType.valueOf(bikeType) }.getOrDefault(BikeType.ROAD),
    crankLengthMm = crankLengthMm,
    frameStackMm = frameStackMm,
    frameReachMm = frameReachMm,
    stemLengthMm = stemLengthMm,
    spacersHeightMm = spacersHeightMm,
    torsoMm = torsoMm,
    armMm = armMm,
    stemAngleDeg = stemAngleDeg
)
