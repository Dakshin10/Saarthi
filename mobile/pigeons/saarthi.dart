// Pigeon bridge contract — defines the Flutter ↔ Kotlin API for Saarthi.
// This file is the source of truth; generated code lives in
//   mobile/lib/platform/saarthi_api.dart (Dart)
//   mobile/android/app/src/main/kotlin/ai/saarthi/bridge/ (Kotlin)
// Run: dart run pigeon --input pigeons/saarthi.dart

import 'package:pigeon/pigeon.dart';

// ---------------------------------------------------------------------------
// Enumerations
// ---------------------------------------------------------------------------

enum SessionStateEnum {
  idle,
  listening,
  transcribing,
  understanding,
  confirmingIntent,
  answering,
  guiding,
  waitingForUser,
  verifying,
  recovering,
  sensitiveHold,
  paused,
  done,
}

enum PermissionStatusEnum {
  granted,
  denied,
  permanentlyDenied,
  restricted,
}

// ---------------------------------------------------------------------------
// Data classes
// ---------------------------------------------------------------------------

class PreferencesData {
  PreferencesData({
    required this.language,
    required this.speechRate,
    required this.captionScript,
    required this.echoEnabled,
    required this.visualFallback,
    required this.shareContactNames,
  });

  String language;
  double speechRate;
  String captionScript;
  bool echoEnabled;
  bool visualFallback;
  bool shareContactNames;
}

class PermissionsStatus {
  PermissionsStatus({
    required this.accessibility,
    required this.microphone,
    required this.notification,
    required this.batteryOptimization,
  });

  PermissionStatusEnum accessibility;
  PermissionStatusEnum microphone;
  PermissionStatusEnum notification;
  PermissionStatusEnum batteryOptimization;
}

class SessionStateData {
  SessionStateData({
    required this.state,
    this.sessionId,
    this.stepIndex,
    this.stepTotal,
  });

  SessionStateEnum state;
  String? sessionId;
  int? stepIndex;
  int? stepTotal;
}

class CaptionData {
  CaptionData({
    required this.speechText,
    required this.captionText,
    required this.stepIndex,
    required this.stepTotal,
  });

  String speechText;
  String captionText;
  int stepIndex;
  int stepTotal;
}

class ErrorData {
  ErrorData({required this.code, required this.message});

  String code;
  String message;
}

// ---------------------------------------------------------------------------
// Host API — Flutter calls these (implemented in Kotlin)
// ---------------------------------------------------------------------------

@HostApi()
abstract class SaarthiHostApi {
  /// Start a new guidance session.
  @async
  String startSession();

  /// End the active session.
  @async
  void endSession(String sessionId);

  /// Open the microphone for voice input.
  @async
  void openMic();

  /// Close the microphone.
  @async
  void closeMic();

  /// Get current user preferences.
  @async
  PreferencesData getPreferences();

  /// Save user preferences.
  @async
  void setPreferences(PreferencesData prefs);

  /// Get current permission status.
  @async
  PermissionsStatus getPermissionsStatus();

  /// Request microphone permission.
  @async
  PermissionStatusEnum requestMicrophonePermission();

  /// Request notification permission (Android 13+).
  @async
  PermissionStatusEnum requestNotificationPermission();

  /// Open the accessibility settings screen.
  void openAccessibilitySettings();

  /// Open battery optimization settings for Saarthi.
  void openBatteryOptimizationSettings();

  /// Check if Tamil TTS voice is installed.
  @async
  bool isTamilTtsAvailable();

  /// Sync the resolved backend base URL from Flutter to Android native clients.
  @async
  void setBackendBaseUrl(String baseUrl);

  /// Detect whether the current runtime is an Android emulator.
  @async
  bool isEmulator();
}

// ---------------------------------------------------------------------------
// Flutter API — Kotlin calls these (implemented in Flutter/Dart)
// ---------------------------------------------------------------------------

@FlutterApi()
abstract class SaarthiFlutterApi {
  /// Session state changed.
  void onSessionStateChanged(SessionStateData state);

  /// New caption / speech text to display.
  void onCaption(CaptionData caption);

  /// An error occurred.
  void onError(ErrorData error);

  /// Transcript received from Wispr.
  void onTranscript(String transcript);
}
