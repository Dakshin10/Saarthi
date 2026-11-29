// GENERATED FILE — DO NOT EDIT BY HAND.
// Source of truth: backend/app/recipes/**/*.json
// Regenerate with: python scripts/generate_offline_recipes.py

import 'dart:convert';

import 'app_language.dart';
import 'backend_api.dart';

class OfflineRecipes {
  static const String _rawJson = r'''
[
  {
    "recipeId": "settings.display_font_size.v1",
    "version": "1.0",
    "appPackage": "com.android.settings",
    "intentKeywords": [
      "phone text size",
      "display size",
      "phone font size",
      "system font",
      "screen text"
    ],
    "steps": [
      {
        "stepId": "d1",
        "caption": "Open Settings",
        "speechText": "Settings-ai thiravum.",
        "labels": [
          "Settings",
          "அமைப்புகள்"
        ],
        "viewIdHints": [],
        "roles": [
          "link_or_row",
          "image_button"
        ],
        "regionHint": null,
        "expectedPackage": "com.android.settings"
      },
      {
        "stepId": "d2",
        "caption": "Display",
        "speechText": "Display-ai thodunga.",
        "labels": [
          "Display",
          "Display & touch",
          "திரை"
        ],
        "viewIdHints": [
          "display"
        ],
        "roles": [
          "text",
          "list_item"
        ],
        "regionHint": null,
        "expectedPackage": null
      },
      {
        "stepId": "d3",
        "caption": "Display size and text",
        "speechText": "Display size and text-ai thodunga.",
        "labels": [
          "Display size and text",
          "Font size"
        ],
        "viewIdHints": [
          "font_size"
        ],
        "roles": [
          "text",
          "list_item"
        ],
        "regionHint": null,
        "expectedPackage": null
      }
    ]
  },
  {
    "recipeId": "whatsapp.font_size.v2",
    "version": "2.0",
    "appPackage": "com.whatsapp",
    "intentKeywords": [
      "font",
      "font size",
      "text size",
      "larger text",
      "smaller text",
      "perusa",
      "ezhuthu",
      "பெரிய எழுத்து",
      "சிறிய எழுத்து",
      "எழுத்து அளவு"
    ],
    "steps": [
      {
        "stepId": "s1",
        "caption": "Open WhatsApp",
        "speechText": "WhatsApp-ai thiravum.",
        "labels": [
          "WhatsApp"
        ],
        "viewIdHints": [],
        "roles": [
          "link_or_row",
          "image_button"
        ],
        "regionHint": null,
        "expectedPackage": "com.whatsapp"
      },
      {
        "stepId": "s2",
        "caption": "⋮ → More options",
        "speechText": "Mela valadhu pakkam moonu pulliya thodunga.",
        "labels": [
          "More options",
          "Menu",
          "மேலும் விருப்பங்கள்"
        ],
        "viewIdHints": [
          "menuitem_overflow",
          "overflow"
        ],
        "roles": [
          "image_button"
        ],
        "regionHint": "top_right",
        "expectedPackage": null
      },
      {
        "stepId": "s3",
        "caption": "Settings",
        "speechText": "Settings-ai thodunga.",
        "labels": [
          "Settings",
          "அமைப்புகள்"
        ],
        "viewIdHints": [
          "settings"
        ],
        "roles": [
          "text",
          "list_item"
        ],
        "regionHint": null,
        "expectedPackage": null
      },
      {
        "stepId": "s4",
        "caption": "Chats",
        "speechText": "Chats-ai thodunga.",
        "labels": [
          "Chats",
          "அரட்டைகள்"
        ],
        "viewIdHints": [
          "chats_settings"
        ],
        "roles": [
          "text",
          "list_item"
        ],
        "regionHint": null,
        "expectedPackage": null
      },
      {
        "stepId": "s5",
        "caption": "Font size",
        "speechText": "Font size-ai thodunga.",
        "labels": [
          "Font size",
          "எழுத்து அளவு"
        ],
        "viewIdHints": [
          "font_size",
          "pref_font_size"
        ],
        "roles": [
          "text",
          "list_item"
        ],
        "regionHint": null,
        "expectedPackage": null
      },
      {
        "stepId": "s6",
        "caption": "Large",
        "speechText": "Large-ai thodunga.",
        "labels": [
          "Large",
          "பெரியது"
        ],
        "viewIdHints": [
          "font_large"
        ],
        "roles": [
          "radio",
          "text"
        ],
        "regionHint": null,
        "expectedPackage": null
      }
    ]
  }
]
''';

  static List<Map<String, dynamic>>? _cached;

  static List<Map<String, dynamic>> get all {
    return _cached ??= (jsonDecode(_rawJson) as List<dynamic>)
        .cast<Map<String, dynamic>>();
  }

  static GuidancePlan match(String message, AppLanguage lang) {
    final lower = message.trim().toLowerCase();
    Map<String, dynamic>? best;
    var bestScore = 0;
    for (final recipe in all) {
      final keywords = (recipe['intentKeywords'] as List<dynamic>)
          .map((e) => e.toString().toLowerCase());
      var score = 0;
      for (final kw in keywords) {
        if (kw.isNotEmpty && lower.contains(kw)) {
          score += kw.length;
        }
      }
      if (score > bestScore) {
        bestScore = score;
        best = recipe;
      }
    }
    if (best == null) {
      return GuidancePlan(
        replyText: pickLang(
          lang,
          en: "I'm offline and don't have a saved guide for that yet. Try WhatsApp font size or Phone text size, or connect to the server.",
          ta: 'இணையம் இல்லாததால் இதற்கான வழிகாட்டி இல்லை. WhatsApp அல்லது போன் எழுத்து அளவை முயற்சிக்கவும்.',
          hi: 'ऑफ़लाइन होने के कारण इसका गाइड उपलब्ध नहीं है। WhatsApp या फ़ोन टेक्स्ट साइज़ आज़माएँ, या सर्वर से जुड़ें।',
        ),
        appPackage: null,
        steps: const [],
        completionText: '',
        launchTargetOnStart: false,
      );
    }
    final chosen = best;
    final rawSteps = (chosen['steps'] as List<dynamic>).cast<Map<String, dynamic>>();
    final steps = rawSteps
        .map(
          (s) => GuidanceStepItem(
            stepId: s['stepId'] as String?,
            caption: s['caption'] as String,
            speechText: s['speechText'] as String,
            labels: (s['labels'] as List<dynamic>).map((e) => e.toString()).toList(),
            viewIdHints:
                (s['viewIdHints'] as List<dynamic>).map((e) => e.toString()).toList(),
            roles: (s['roles'] as List<dynamic>).map((e) => e.toString()).toList(),
            regionHint: s['regionHint'] as String?,
            expectedPackage: s['expectedPackage'] as String?,
          ),
        )
        .toList();
    return GuidancePlan(
      replyText: pickLang(
        lang,
        en: "Sure! I'll guide you step by step.",
        ta: 'சரி! படிப்படியாக வழிகாட்டுகிறேன்.',
        hi: 'ज़रूर! मैं आपको कदम दर कदम बताऊँगा।',
      ),
      appPackage: chosen['appPackage'] as String?,
      steps: steps,
      completionText: pickLang(
        lang,
        en: 'Done! Task completed.',
        ta: 'முடிந்தது! பணி நிறைவடைந்தது.',
        hi: 'हो गया! कार्य पूरा हुआ।',
      ),
      launchTargetOnStart: false,
    );
  }
}
