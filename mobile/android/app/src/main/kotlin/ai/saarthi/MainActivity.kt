package ai.saarthi

import ai.saarthi.bridge.SaarthiHostApiImpl
import ai.saarthi.session.SessionCoordinator
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine

class MainActivity : FlutterActivity() {
    private val coordinator = SessionCoordinator()

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        SaarthiHostApiImpl(this, coordinator).register(flutterEngine)
    }
}
