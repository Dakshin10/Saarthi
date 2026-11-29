import 'package:flutter/services.dart';

import 'app_language.dart';

/// Typed Dart wrapper over MethodChannel('ai.saarthi/host').
class SaarthiBridge {
  static const MethodChannel _channel = MethodChannel('ai.saarthi/host');

  static void Function(String state)? _onState;
  static void Function(String text, String? language, String? provider)? _onTranscript;
  static void Function(String code, String? provider)? _onError;
  static void Function(String text, String? language, String? provider)? _defaultTranscriptHandler;
  static bool _handlerInstalled = false;

  static void _ensureMethodCallHandler() {
    if (_handlerInstalled) return;
    _handlerInstalled = true;
    _channel.setMethodCallHandler((call) async {
      final args = call.arguments as Map<dynamic, dynamic>?;
      switch (call.method) {
        case 'onVoiceState':
          _onState?.call((args?['state'] as String?) ?? 'IDLE');
          break;
        case 'onVoiceTranscript':
          final text = (args?['text'] as String?) ?? '';
          final lang = args?['language'] as String?;
          final provider = args?['provider'] as String? ?? 'wispr';
          if (text.isNotEmpty) {
            final handler = _onTranscript ?? _defaultTranscriptHandler;
            handler?.call(text, lang, provider);
          }
          break;
        case 'onVoiceError':
          final code = (args?['code'] as String?) ?? 'UNKNOWN';
          final provider = args?['provider'] as String? ?? 'wispr';
          _onError?.call(code, provider);
          break;
      }
    });
  }

  static void setDefaultVoiceTranscriptHandler(
    void Function(String text, String? language, String? provider)? handler,
  ) {
    _defaultTranscriptHandler = handler;
    _ensureMethodCallHandler();
  }

  static Future<bool> startGuidance({
    required List<Map<String, dynamic>> steps,
    required AppLanguage language,
    String completionText = '',
    String? packageName,
    bool launchTargetOnStart = false,
    String? backendUrl,
    String? sessionId,
    String? deviceJwt,
    int eventSeq = 0,
  }) async {
    try {
      final ok = await _channel.invokeMethod<bool>('startGuidance', {
        'steps': steps,
        'language': language.code,
        'completionText': completionText,
        'package': packageName,
        'launchTargetOnStart': launchTargetOnStart,
        'backendUrl': backendUrl,
        'sessionId': sessionId,
        'deviceJwt': deviceJwt,
        'eventSeq': eventSeq,
      });
      return ok ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<void> stopGuidance() async {
    try {
      await _channel.invokeMethod<void>('stopGuidance');
    } catch (_) {}
  }

  static Future<bool> showFloatingBubble({
    AppLanguage? language,
    String? backendUrl,
    String? deviceJwt,
  }) async {
    try {
      final args = <String, dynamic>{};
      if (language != null) args['language'] = language.code;
      if (backendUrl != null) args['backendUrl'] = backendUrl;
      if (deviceJwt != null) args['deviceJwt'] = deviceJwt;
      final ok = await _channel.invokeMethod<bool>(
        'showFloatingBubble',
        args.isEmpty ? null : args,
      );
      return ok ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<void> hideFloatingBubble() async {
    try {
      await _channel.invokeMethod<void>('hideFloatingBubble');
    } catch (_) {}
  }

  static Future<bool> startVoice({
    required AppLanguage language,
    String? backendUrl,
    String? deviceJwt,
    String? wsUrl,
  }) async {
    try {
      final ok = await _channel.invokeMethod<bool>('startVoice', {
        'language': language.code,
        'backendUrl': backendUrl,
        'deviceJwt': deviceJwt,
        'wsUrl': wsUrl,
      });
      return ok ?? false;
    } catch (_) {
      return false;
    }
  }

  /// Explicit user-initiated fallback using Android's native SpeechRecognizer API.
  static Future<bool> startAndroidFallbackVoice({
    required AppLanguage language,
  }) async {
    try {
      final ok = await _channel.invokeMethod<bool>('startAndroidFallbackVoice', {
        'language': language.code,
      });
      return ok ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<void> stopVoice() async {
    try {
      await _channel.invokeMethod<void>('stopVoice');
    } catch (_) {}
  }

  static void setVoiceCallbacks({
    void Function(String state)? onState,
    void Function(String text, String? language, String? provider)? onTranscript,
    void Function(String code, String? provider)? onError,
  }) {
    _onState = onState;
    _onTranscript = onTranscript;
    _onError = onError;
    _ensureMethodCallHandler();
  }

  static Future<Map<String, bool>> getPermissionsStatus() async {
    try {
      final raw = await _channel.invokeMapMethod<String, dynamic>('getPermissionsStatus');
      return {
        'accessibility': (raw?['accessibility'] as bool?) ?? false,
        'overlay': (raw?['overlay'] as bool?) ?? false,
        'batteryOptimization': (raw?['batteryOptimization'] as bool?) ?? false,
      };
    } catch (_) {
      return {'accessibility': false, 'overlay': false, 'batteryOptimization': false};
    }
  }

  static Future<void> openAccessibilitySettings() async {
    try {
      await _channel.invokeMethod<void>('openAccessibilitySettings');
    } catch (_) {}
  }

  static Future<void> openOverlaySettings() async {
    try {
      await _channel.invokeMethod<void>('openOverlaySettings');
    } catch (_) {}
  }

  static Future<void> openBatteryOptimizationSettings() async {
    try {
      await _channel.invokeMethod<void>('openBatteryOptimizationSettings');
    } catch (_) {}
  }
}
