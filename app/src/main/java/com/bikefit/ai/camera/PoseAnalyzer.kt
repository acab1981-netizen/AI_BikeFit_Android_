package com.bikefit.ai.camera

import android.graphics.PointF
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.bikefit.ai.domain.analysis.FramePose
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.accurate.AccuratePoseDetectorOptions

class PoseAnalyzer(
    private val onPoseDetected: (FramePose?, Int, Int) -> Unit
) : ImageAnalysis.Analyzer {

    private val detector = PoseDetection.getClient(
        AccuratePoseDetectorOptions.Builder()
            .setDetectorMode(AccuratePoseDetectorOptions.STREAM_MODE)
            .build()
    )

    @OptIn(ExperimentalGetImage::class)
    override fun analyze(imageProxy: ImageProxy) {
        val mediaImage = imageProxy.image ?: run { imageProxy.close(); return }
        val rotation = imageProxy.imageInfo.rotationDegrees
        val inputImage = InputImage.fromMediaImage(mediaImage, rotation)

        val imgW = if (rotation == 90 || rotation == 270) imageProxy.height else imageProxy.width
        val imgH = if (rotation == 90 || rotation == 270) imageProxy.width else imageProxy.height

        detector.process(inputImage)
            .addOnSuccessListener { pose ->
                val lHip = pose.getPoseLandmark(PoseLandmark.LEFT_HIP)
                val rHip = pose.getPoseLandmark(PoseLandmark.RIGHT_HIP)

                if (lHip == null || rHip == null) {
                    onPoseDetected(null, imgW, imgH)
                    return@addOnSuccessListener
                }

                // Выбираем сторону, которая ближе к камере (меньше Z или выше достоверность)
                val useLeft = if (kotlin.math.abs(lHip.inFrameLikelihood - rHip.inFrameLikelihood) > 0.15f) {
                    lHip.inFrameLikelihood > rHip.inFrameLikelihood
                } else {
                    lHip.position3D.z < rHip.position3D.z
                }

                val ids = if (useLeft) {
                    listOf(
                        PoseLandmark.LEFT_SHOULDER, PoseLandmark.LEFT_ELBOW, PoseLandmark.LEFT_WRIST,
                        PoseLandmark.LEFT_HIP, PoseLandmark.LEFT_KNEE, PoseLandmark.LEFT_ANKLE
                    )
                } else {
                    listOf(
                        PoseLandmark.RIGHT_SHOULDER, PoseLandmark.RIGHT_ELBOW, PoseLandmark.RIGHT_WRIST,
                        PoseLandmark.RIGHT_HIP, PoseLandmark.RIGHT_KNEE, PoseLandmark.RIGHT_ANKLE
                    )
                }

                val landmarks = ids.mapNotNull { pose.getPoseLandmark(it) }
                if (landmarks.size == 6 && landmarks.all { it.inFrameLikelihood > 0.65f }) {
                    val pts = landmarks.map { PointF(it.position.x, it.position.y) }
                    onPoseDetected(
                        FramePose(System.currentTimeMillis(), pts[0], pts[1], pts[2], pts[3], pts[4], pts[5]),
                        imgW,
                        imgH
                    )
                } else {
                    onPoseDetected(null, imgW, imgH)
                }
            }
            .addOnCompleteListener { imageProxy.close() }
    }

    fun close() {
        detector.close()
    }
}
