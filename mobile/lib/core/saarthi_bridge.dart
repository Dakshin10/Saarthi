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
    String? settingsAction,
    bool launchTargetOnStart = false,
    bool liveAgentMode = false,
    String? backendUrl,
    String? sessionId,
    String? deviceJwt,
    int eventSeq = 0,
    Map<String, dynamic>? goalPost,
    Map<String, dynamic>? appVersionRange,
  }) async {
    try {
      final ok = await _channel.invokeMethod<bool>('startGuidance', {
        'steps': steps,
        'language': language.code,
        'completionText': completionText,
        'package': packageName,
        if (settingsAction != null) 'settingsAction': settingsAction,
        'launchTargetOnStart': launchTargetOnStart,
        'liveAgentMode': liveAgentMode,
        'backendUrl': backendUrl,
        'sessionId': sessionId,
        'deviceJwt': deviceJwt,
        'eventSeq': eventSeq,
        if (goalPost != null) 'goalPost': goalPost,
        if (appVersionRange != null) 'appVersionRange': appVersionRange,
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

  static Future<void> showPreparingGuide({
    required String caption,
    required AppLanguage language,
  }) async {
    try {
      await _channel.invokeMethod<void>('showPreparingGuide', {
        'caption': caption,
        'language': language.code,
      });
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

  static Future<bool> isOnline() async {
    try {
      final ok = await _channel.invokeMethod<bool>('isOnline');
      return ok ?? true;
    } catch (_) {
      return true;
    }
  }

  static Future<void> setBackendBaseUrl(String baseUrl) async {
    try {
      await _channel.invokeMethod<void>('setBackendBaseUrl', {'baseUrl': baseUrl});
    } catch (_) {}
  }

  static Future<bool> isEmulator() async {
    try {
      final ok = await _channel.invokeMethod<bool>('isEmulator');
      return ok ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> syncMemoryPack(String packageName) async {
    try {
      final ok = await _channel.invokeMethod<bool>(
        'syncMemoryPack',
        {'packageName': packageName},
      );
      return ok ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<Map<String, dynamic>?> matchOfflineTask(
    String query, {
    String? appPackage,
    String language = 'en',
  }) async {
    try {
      final raw = await _channel.invokeMapMethod<dynamic, dynamic>(
        'matchOfflineTask',
        {
          'query': query,
          if (appPackage != null) 'appPackage': appPackage,
          'language': language,
        },
      );
      if (raw == null) return null;
      return raw.map((k, v) => MapEntry(k.toString(), v));
    } catch (_) {
      return null;
    }
  }

  static Future<void> playOfflineVoicePrompt(AppLanguage language) async {
    try {
      await _channel.invokeMethod<bool>(
        'playOfflineVoicePrompt',
        {'language': language.code},
      );
    } catch (_) {}
  }

  static Future<void> speak(String text, String languageCode) async {
    try {
      await _channel.invokeMethod<void>(
        'speak',
        {'text': text, 'language': languageCode},
      );
    } catch (_) {}
  }

  /// Offers a short utterance to the active guide as a control command
  /// ("show me again", "repeat", "back", "stop"). True only when the native side
  /// explicitly reports it handled the command.
  static Future<bool> handleVoiceCommand(String text) async {
    try {
      final raw = await _channel.invokeMethod<dynamic>('handleVoiceCommand', {'text': text});
      return raw is Map && raw['handled'] == true;
    } catch (_) {
      return false;
    }
  }

  /// Records one spoken utterance (auto-stops on silence). Returns WAV bytes, or null
  /// when nothing was said or the mic is unavailable.
  static Future<Uint8List?> recordVoiceClip() async {
    try {
      return await _channel.invokeMethod<Uint8List>('recordVoiceClip');
    } catch (_) {
      return null;
    }
  }

  /// Speaks [text] aloud and completes when playback has finished.
  static Future<void> speakAndWait(String text, String languageCode) async {
    try {
      await _channel.invokeMethod<bool>(
        'speakAndWait',
        {'text': text, 'language': languageCode},
      );
    } catch (_) {}
  }

  static Future<void> stopVoiceInput() async {
    try {
      await _channel.invokeMethod<bool>('stopVoiceInput');
    } catch (_) {}
  }

  static Future<bool> launchPackage(String packageName) async {
    try {
      final ok = await _channel.invokeMethod<bool>(
        'launchPackage',
        {'package': packageName},
      );
      return ok ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<List<Map<String, String>>> getInstalledApps() async {
    try {
      final raw = await _channel.invokeListMethod<dynamic>('getInstalledApps');
      if (raw == null) return const [];
      return raw
          .whereType<Map<dynamic, dynamic>>()
          .map((m) => {
                'label': (m['label'] ?? '').toString(),
                'packageName': (m['packageName'] ?? '').toString(),
              })
          .where((m) => m['packageName']!.isNotEmpty)
          .toList();
    } catch (_) {
      return const [];
    }
  }

  static Future<Map<String, dynamic>?> getDeviceProfile() async {
    try {
      final raw =
          await _channel.invokeMapMethod<String, dynamic>('getDeviceProfile');
      return raw;
    } catch (_) {
      return null;
    }
  }

  static Future<int?> getAppVersionCode(String packageName) async {
    try {
      final raw = await _channel.invokeMethod<dynamic>(
        'getAppVersionCode',
        {'package': packageName},
      );
      if (raw is int) return raw;
      if (raw is num) return raw.toInt();
      return int.tryParse(raw?.toString() ?? '');
    } catch (_) {
      return null;
    }
  }

  static Future<Map<String, String>?> resolveInstalledApp(String query) async {
    try {
      final raw = await _channel.invokeMapMethod<String, dynamic>(
        'resolveInstalledApp',
        {'query': query},
      );
      if (raw == null || raw['packageName'] == null) return null;
      return {
        'packageName': raw['packageName'].toString(),
        'label': (raw['label'] ?? raw['packageName']).toString(),
        if (raw['settingsAction'] != null)
          'settingsAction': raw['settingsAction'].toString(),
      };
    } catch (_) {
      return null;
    }
  }

  static Future<bool> startCircleToAsk(
    AppLanguage language, {
    String? backendUrl,
    String? sessionId,
    String? deviceJwt,
  }) async {
    try {
      final ok = await _channel.invokeMethod<bool>(
        'startCircleToAsk',
        {
          'language': language.code,
          if (backendUrl != null) 'backendUrl': backendUrl,
          if (sessionId != null) 'sessionId': sessionId,
          if (deviceJwt != null) 'deviceJwt': deviceJwt,
        },
      );
      return ok ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<void> setVoiceUiState(String state) async {
    try {
      await _channel.invokeMethod<bool>('setVoiceUiState', {'state': state});
    } catch (_) {}
  }

  static Future<void> pushVoiceRms(double rms) async {
    try {
      await _channel.invokeMethod<bool>('pushVoiceRms', {'rms': rms});
    } catch (_) {}
  }

  static Future<bool> openSimpleLauncher() async {
    try {
      final ok = await _channel.invokeMethod<bool>('openSimpleLauncher');
      return ok ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> openDefaultHomeSettings() async {
    try {
      final ok = await _channel.invokeMethod<bool>('openDefaultHomeSettings');
      return ok ?? false;
    } catch (_) {
      return false;
    }
  }
}
