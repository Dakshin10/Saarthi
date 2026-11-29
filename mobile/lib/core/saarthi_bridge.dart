import 'package:flutter/services.dart';

import 'app_language.dart';

/// Typed Dart wrapper over MethodChannel('ai.saarthi/host').
class SaarthiBridge {
  static const MethodChannel _channel = MethodChannel('ai.saarthi/host');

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

  static Future<bool> showFloatingBubble() async {
    try {
      final ok = await _channel.invokeMethod<bool>('showFloatingBubble');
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

  static Future<void> stopVoice() async {
    try {
      await _channel.invokeMethod<void>('stopVoice');
    } catch (_) {}
  }

  static void setVoiceCallbacks({
    void Function(String state)? onState,
    void Function(String text, String? language)? onTranscript,
    void Function(String code)? onError,
  }) {
    _channel.setMethodCallHandler((call) async {
      final args = call.arguments as Map<dynamic, dynamic>?;
      switch (call.method) {
        case 'onVoiceState':
          onState?.call((args?['state'] as String?) ?? 'IDLE');
          break;
        case 'onVoiceTranscript':
          final text = (args?['text'] as String?) ?? '';
          final lang = args?['language'] as String?;
          if (text.isNotEmpty) onTranscript?.call(text, lang);
          break;
        case 'onVoiceError':
          onError?.call((args?['code'] as String?) ?? 'UNKNOWN');
          break;
      }
    });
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
