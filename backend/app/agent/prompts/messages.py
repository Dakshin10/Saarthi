"""Filler, error, and Guided Mode message catalogue (English / Tamil / Hindi, <= 15 words)."""
from __future__ import annotations

MESSAGE_CATALOGUE: dict[str, dict[str, dict[str, str]]] = {
    "filler_slow_path": {
        "ta_mixed": {
            "speech": "Oru nimisham, paakuren…",
            "caption": "One moment, checking…",
        },
        "ta": {
            "speech": "ஒரு நிமிடம், பார்க்கிறேன்…",
            "caption": "ஒரு நிமிடம், பார்க்கிறேன்…",
        },
        "en": {
            "speech": "One moment, let me check…",
            "caption": "One moment, checking…",
        },
        "hi": {
            "speech": "एक मिनट, देख रहा हूँ…",
            "caption": "एक मिनट, जाँच रहा हूँ…",
        },
    },
    "network_error": {
        "ta_mixed": {
            "speech": "Internet konjam slow-a irukku. Thirumba muyarchi pannunga.",
            "caption": "Network is slow. Please try again.",
        },
        "ta": {
            "speech": "இணையம் மெதுவாக உள்ளது. மீண்டும் முயற்சிக்கவும்.",
            "caption": "இணையம் மெதுவாக உள்ளது. மீண்டும் முயற்சிக்கவும்.",
        },
        "en": {
            "speech": "The network is slow. Please try again.",
            "caption": "Network is slow. Please try again.",
        },
        "hi": {
            "speech": "इंटरनेट थोड़ा धीमा है। कृपया फिर से कोशिश करें।",
            "caption": "इंटरनेट धीमा है। फिर से कोशिश करें।",
        },
    },
    "quota_exceeded": {
        "ta_mixed": {
            "speech": "Innaikku voice limit mudinjiduchu. Type panni kelunga.",
            "caption": "Daily voice limit reached. You can type instead.",
        },
        "ta": {
            "speech": "இன்றைய குரல் வரம்பு முடிந்தது. தட்டச்சு செய்யவும்.",
            "caption": "இன்றைய குரல் வரம்பு முடிந்தது. தட்டச்சு செய்யவும்.",
        },
        "en": {
            "speech": "Daily voice limit reached. Please type your request.",
            "caption": "Daily voice limit reached. You can type instead.",
        },
        "hi": {
            "speech": "आज की वॉइस सीमा पूरी हो गई है। टाइप करें।",
            "caption": "दैनिक सीमा पूरी हुई। टाइप करें।",
        },
    },
    "cant_find": {
        "ta_mixed": {
            "speech": "Indha screen-la adha kaanala. Konjam scroll pannunga.",
            "caption": "Could not find that here. Please scroll.",
        },
        "ta": {
            "speech": "இந்த திரையில் அதை காணவில்லை. கீழே நகர்த்தவும்.",
            "caption": "இந்த திரையில் அதை காணவில்லை. கீழே நகர்த்தவும்.",
        },
        "en": {
            "speech": "I could not find that on this screen. Please scroll.",
            "caption": "Could not find that here. Please scroll.",
        },
        "hi": {
            "speech": "यह इस स्क्रीन पर नहीं दिखा। थोड़ा स्क्रॉल करें।",
            "caption": "यहाँ नहीं मिला। थोड़ा स्क्रॉल करें।",
        },
    },
    "scroll_down": {
        "ta_mixed": {
            "speech": "Konjam keezha scroll pannunga.",
            "caption": "Scroll down a little",
        },
        "ta": {
            "speech": "திரையை கொஞ்சம் கீழே நகர்த்தவும்.",
            "caption": "கொஞ்சம் கீழே நகர்த்தவும்",
        },
        "en": {
            "speech": "Scroll down a little.",
            "caption": "Scroll down a little",
        },
        "hi": {
            "speech": "थोड़ा नीचे स्क्रॉल करें।",
            "caption": "थोड़ा नीचे स्क्रॉल करें",
        },
    },
    "scroll_up": {
        "ta_mixed": {
            "speech": "Konjam mela scroll pannunga.",
            "caption": "Scroll up a little",
        },
        "ta": {
            "speech": "திரையை கொஞ்சம் மேலே நகர்த்தவும்.",
            "caption": "கொஞ்சம் மேலே நகர்த்தவும்",
        },
        "en": {
            "speech": "Scroll up a little.",
            "caption": "Scroll up a little",
        },
        "hi": {
            "speech": "थोड़ा ऊपर स्क्रॉल करें।",
            "caption": "थोड़ा ऊपर स्क्रॉल करें",
        },
    },
    "wrong_tap": {
        "ta_mixed": {
            "speech": "Parava illai, thirumba pogaalam.",
            "caption": "That's okay — let's go back",
        },
        "ta": {
            "speech": "பரவாயில்லை — பின்னால் செல்லலாம்.",
            "caption": "பரவாயில்லை — பின்னால் செல்லலாம்",
        },
        "en": {
            "speech": "That's okay — let's go back.",
            "caption": "That's okay — let's go back",
        },
        "hi": {
            "speech": "कोई बात नहीं — वापस चलते हैं।",
            "caption": "कोई बात नहीं — वापस चलते हैं",
        },
    },
    "target_missing": {
        "ta_mixed": {
            "speech": "Button kaanala, naan udhavi panren.",
            "caption": "I can't see the button — let me help",
        },
        "ta": {
            "speech": "பொத்தான் தெரியவில்லை — நான் உதவுகிறேன்.",
            "caption": "பொத்தான் தெரியவில்லை — நான் உதவுகிறேன்",
        },
        "en": {
            "speech": "I can't see the button — let me help.",
            "caption": "I can't see the button — let me help",
        },
        "hi": {
            "speech": "बटन नहीं दिख रहा — मैं मदद करता हूँ।",
            "caption": "बटन नहीं दिख रहा — मैं मदद करता हूँ",
        },
    },
    "graceful_exit": {
        "ta_mixed": {
            "speech": "Sari, ippo niruthuren. Need help? Mic-ai thodunga.",
            "caption": "Stopped for now. Tap the mic anytime.",
        },
        "ta": {
            "speech": "சரி, இப்போது நிறுத்துகிறேன். உதவிக்கு மைக்கை தொடவும்.",
            "caption": "நிறுத்தப்பட்டது. மைக்கை தொடவும்.",
        },
        "en": {
            "speech": "Okay, stopping for now. Tap the mic anytime.",
            "caption": "Stopped for now. Tap the mic anytime.",
        },
        "hi": {
            "speech": "ठीक है, अभी रुकते हैं। मदद के लिए माइक दबाएँ।",
            "caption": "अभी रुका हुआ है। माइक दबाएँ।",
        },
    },
    "fast_path_only": {
        "ta_mixed": {
            "speech": "Server busy-a irukku, aana vazhi kaata mudiyum.",
            "caption": "High demand — using quick guide mode.",
        },
        "ta": {
            "speech": "சர்வர் பரபரப்பாக உள்ளது, விரைவு வழிகாட்டி தொடர்கிறது.",
            "caption": "விரைவு வழிகாட்டி முறை.",
        },
        "en": {
            "speech": "Server is busy, continuing in quick guide mode.",
            "caption": "High demand — using quick guide mode.",
        },
        "hi": {
            "speech": "सर्वर व्यस्त है, त्वरित गाइड मोड में जारी है।",
            "caption": "त्वरित गाइड मोड चालू है।",
        },
    },
    "stop": {
        "ta_mixed": {
            "speech": "Sari, nirutharen. Udhavi venumna mic-a thodunga.",
            "caption": "Stopped. Tap mic when you need help.",
        },
        "ta": {
            "speech": "சரி, நிறுத்துகிறேன். உதவிக்கு மைக்கை தொடவும்.",
            "caption": "நிறுத்தப்பட்டது. மைக்கை தொடவும்.",
        },
        "en": {
            "speech": "Okay, stopping now. Tap the mic anytime.",
            "caption": "Stopped. Tap the mic anytime.",
        },
        "hi": {
            "speech": "ठीक है, रुकते हैं। मदद के लिए माइक दबाएँ।",
            "caption": "रुक गया। माइक दबाएँ।",
        },
    },
    "repeat_fallback": {
        "ta_mixed": {
            "speech": "Enna udhavi venum? Thirumba sollunga.",
            "caption": "Please say that again.",
        },
        "ta": {
            "speech": "என்ன உதவி வேண்டும்? மீண்டும் சொல்லவும்.",
            "caption": "மீண்டும் சொல்லவும்.",
        },
        "en": {
            "speech": "What would you like help with? Please say again.",
            "caption": "Please say that again.",
        },
        "hi": {
            "speech": "आपको क्या मदद चाहिए? कृपया फिर से बोलें।",
            "caption": "कृपया फिर से बोलें।",
        },
    },
    "yes_ack": {
        "ta_mixed": {
            "speech": "Sari! Aduthu enna seiyanum sollunga.",
            "caption": "Okay! Tell me what you want to do.",
        },
        "ta": {
            "speech": "சரி! அடுத்து என்ன செய்ய வேண்டும்?",
            "caption": "சரி! அடுத்து என்ன செய்ய வேண்டும்?",
        },
        "en": {
            "speech": "Okay! Tell me what you would like to do.",
            "caption": "Okay! How can I help?",
        },
        "hi": {
            "speech": "ठीक है! बताइए आपको क्या करना है।",
            "caption": "ठीक है! क्या मदद चाहिए?",
        },
    },
    "no_ack": {
        "ta_mixed": {
            "speech": "Sari, vera enna udhavi venum?",
            "caption": "Okay, what else can I help with?",
        },
        "ta": {
            "speech": "சரி, வேறு என்ன உதவி வேண்டும்?",
            "caption": "வேறு என்ன உதவி வேண்டும்?",
        },
        "en": {
            "speech": "Okay, what else can I help you with?",
            "caption": "Okay, what else can I help with?",
        },
        "hi": {
            "speech": "ठीक है, आपको और क्या मदद चाहिए?",
            "caption": "और क्या मदद चाहिए?",
        },
    },
}


def get_message(key: str, language: str = "ta_mixed") -> dict[str, str]:
    entry = MESSAGE_CATALOGUE.get(key, MESSAGE_CATALOGUE["cant_find"])
    if language in entry:
        return entry[language]
    if language == "en":
        return entry["en"]
    if language == "hi":
        return entry["hi"]
    return entry["ta_mixed"]
