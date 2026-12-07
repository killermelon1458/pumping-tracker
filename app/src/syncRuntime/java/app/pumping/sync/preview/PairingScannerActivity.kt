package app.pumping.sync.preview

import android.os.Bundle
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.DecoratedBarcodeView

/** ZXing's capture lifecycle owns permission, preview rotation and result delivery. */
class PairingScannerActivity : CaptureActivity() {
    private lateinit var scanner: DecoratedBarcodeView

    override fun initializeContent(): DecoratedBarcodeView =
        super.initializeContent().also { scanner = it }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // CaptureManager initializes a new CameraSettings from the scan intent inside onCreate.
        // Apply these preferences afterward, before onResume opens the camera.
        scanner.cameraSettings = scanner.cameraSettings.apply {
            isAutoFocusEnabled = true
            isContinuousFocusEnabled = true
            isMeteringEnabled = true
        }
        scanner.barcodeView.marginFraction = 0.07
    }
}
