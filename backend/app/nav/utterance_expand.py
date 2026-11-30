"""Localized user-utterance expansion (EN, TA, HI, Tanglish, Hinglish).

Strictly expands user query phrasing in NavDestination / synthetic_utterances_json
for retrieval training & recall. Never translates or modifies NavEdge UI labels,
and strictly holds out original seed utterances to guarantee zero train/eval leakage.
"""

from __future__ import annotations

import json
import re
from pathlib import Path

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.db.models import NavDestinationRow
from app.nav.ingest import detect_pii_reason
from app.nav.seed_importer import DEFAULT_SEED_PATH, load_kb_seed
from app.nav.seed_schema import SeedTask, is_runtime_placeholder

BUCKETS: tuple[str, ...] = ("en", "ta", "hi", "tanglish", "hinglish")

# Curated domain concept stems (user phrasing only, never UI control labels) per task id.
# Deliberately uses varied phrasing so held-out seed utterances remain unseen test queries.
_TASK_CONCEPTS: dict[str, dict[str, list[str]]] = {
    "sys.font_size": {
        "en": [
            "bigger font",
            "phone text size",
            "enlarge system letters",
            "readable words",
            "large font setting",
        ],
        "ta": ["எழுத்து பெரிதாக்க", "போன் எழுத்து சைஸ்", "எழுத்துக்களை பெரிதுபடுத்த", "படிக்க எளிதாக எழுத்து"],
        "hi": ["फ़ॉन्ट का आकार", "फोन के अक्षर बड़ा", "लिखावट बड़ी", "टेक्स्ट साइज बड़ा"],
        "tanglish": [
            "phone letters perusa",
            "ezhuthu size change",
            "words perusa theriya",
            "font zoom",
        ],
        "hinglish": [
            "phone font size badhana",
            "akshar bade karna",
            "text size change",
            "bada dikhna",
        ],
    },
    "sys.display_size": {
        "en": [
            "screen zoom",
            "larger display icons",
            "scale screen up",
            "bigger UI buttons",
            "enlarge whole display",
        ],
        "ta": ["திரை அளவு", "ஐகான்களை பெரிதாக்க", "ஸ்கிரீன் ஜூம்", "பட்டன் சைஸ் பெரிதாக்க"],
        "hi": ["स्क्रीन ज़ूम", "आइकन बड़े", "डिस्प्ले साइज", "बटन बड़े दिखाओ"],
        "tanglish": [
            "icons perusa panna",
            "display zoom pannu",
            "screen items big",
            "button size perusa",
        ],
        "hinglish": [
            "screen zoom badhana",
            "icons bade dikhe",
            "display size bada",
            "sab kuch bada",
        ],
    },
    "sys.bluetooth_on": {
        "en": [
            "enable bluetooth",
            "pair wireless headset",
            "switch bluetooth on",
            "bluetooth settings",
            "connect speaker",
        ],
        "ta": ["ப்ளூடூத் இயக்க", "ஹெட்செட் இணைக்க", "ப்ளூடூத் செட்டிங்ஸ்", "ஸ்பீக்கர் கனெக்ட்"],
        "hi": ["ब्लूटूथ ऑन", "ईयरफोन जोड़ना", "ब्लूटूथ सेटिंग", "हेडफोन कनेक्ट"],
        "tanglish": ["bluetooth podu", "earphone pair panna", "wireless speaker connect", "bt on"],
        "hinglish": ["bluetooth chalu", "earphone jodo", "bluetooth connect", "headphone lagao"],
    },
    "sys.wifi_connect": {
        "en": [
            "join wifi",
            "internet wifi setup",
            "connect wireless network",
            "open wifi list",
            "turn wifi on",
        ],
        "ta": ["வை-ஃபை இணைக்க", "இன்டர்நெட் வைஃபை", "நெட்வொர்க் தேர்ந்தெடுக்க", "வைஃபை ஆன்"],
        "hi": ["वाई-फ़ाई जोड़ना", "इंटरनेट वाईफाई", "नेटवर्क चुनना", "वाईफाई चालू"],
        "tanglish": ["wifi join panna", "home wifi connect", "net podu", "wifi list open"],
        "hinglish": ["wifi lagana", "internet wifi jodo", "wifi chalu", "router se connect"],
    },
    "sys.brightness": {
        "en": [
            "screen brightness",
            "brighten display",
            "adjust light level",
            "dim or bright screen",
            "sunlight visibility",
        ],
        "ta": ["திரை வெளிச்சம்", "பிரகாசம் கூட்ட", "ஸ்கிரீன் லைட்", "வெளிச்ச அளவு"],
        "hi": ["स्क्रीन की रोशनी", "ब्राइटनेस बढ़ाना", "डिस्प्ले चमक", "रोशनी तेज"],
        "tanglish": [
            "screen light jaasthi",
            "brightness kootu",
            "velicham kammiya irukku",
            "display bright",
        ],
        "hinglish": [
            "screen roshni badhao",
            "brightness tej karo",
            "light kam dikh rahi",
            "display chamak",
        ],
    },
    "sys.volume_ring": {
        "en": [
            "ring volume loud",
            "call sound louder",
            "raise ringer level",
            "increase incoming sound",
            "ringtone volume",
        ],
        "ta": ["ரிங் சத்தம் கூட்ட", "கால் வால்யூம்", "அழைப்பு ஒலி பெரிதாக்க", "சவுண்ட் அதிகரிக்க"],
        "hi": ["रिंग आवाज़ तेज", "कॉल वॉल्यूम", "घंटी की आवाज़", "साउंड बढ़ाना"],
        "tanglish": ["call ring sound jasthi", "volume kootu", "mani satham", "sound full vai"],
        "hinglish": ["ghanti awaaz tej", "ring volume badhao", "call sound full", "awaaz kam hai"],
    },
    "sys.ringtone_change": {
        "en": [
            "pick new ringtone",
            "set incoming call tone",
            "change phone ring sound",
            "audio ringtone",
            "call melody",
        ],
        "ta": ["புதிய ரிங்டோன்", "அழைப்பு இசை மாற்ற", "கால் டோன் செட்", "ரிங் சவுண்ட் மாற்ற"],
        "hi": ["नई रिंगटोन लगाना", "कॉल टोन बदलना", "फ़ोन की घंटी", "रिंगटोन चुनना"],
        "tanglish": [
            "call paatu maathu",
            "ringtone set panna",
            "new tune vai",
            "ring sound change",
        ],
        "hinglish": [
            "ringtone lagani hai",
            "naya gaana ringtone",
            "call tune badalna",
            "ring sound",
        ],
    },
    "sys.dark_mode": {
        "en": [
            "dark theme toggle",
            "black background screen",
            "night display mode",
            "turn on dark appearance",
            "switch theme dark",
        ],
        "ta": ["டார்க் தீம்", "கருப்பு திரை", "இரவு பயன்முறை", "டார்க் மோடு இயக்க"],
        "hi": ["डार्क थीम", "काली स्क्रीन", "नाइट मोड", "अंधेरा मोड"],
        "tanglish": [
            "black screen theme",
            "night mode podu",
            "dark theme on",
            "white light vendam",
        ],
        "hinglish": [
            "kala theme lagao",
            "night mode chalu",
            "dark screen karna",
            "safed light band",
        ],
    },
    "sys.screen_timeout": {
        "en": [
            "screen sleep delay",
            "display off timer",
            "prevent quick lock",
            "auto lock timeout",
            "stay awake longer",
        ],
        "ta": ["திரை அணைதல் நேரம்", "ஸ்கிரீன் லாக் நேரம்", "விரைவில் அணைவதை நிறுத்த", "ஸ்லீப் டைம்"],
        "hi": ["स्क्रीन बंद समय", "लॉक टाइम बढ़ाना", "डिस्प्ले टाइमआउट", "जल्दी बंद रोकना"],
        "tanglish": [
            "screen sikiram off aagudhu",
            "lock time kootu",
            "display timeout change",
            "sleep delay",
        ],
        "hinglish": [
            "screen jaldi band",
            "sleep time badhao",
            "lock delay set",
            "display der tak on",
        ],
    },
    "sys.torch": {
        "en": [
            "flashlight switch",
            "turn light beam on",
            "camera flash torch",
            "back LED light",
            "handy torch",
        ],
        "ta": ["டார்ச் லைட்", "பிளாஷ் விளக்கு", "கைவிளக்கு ஆன்", "பின் லைட் போடு"],
        "hi": ["फ्लैशलाइट जलाना", "मोबाइल टॉर्च", "पीछे की बत्ती", "लाइट ऑन करना"],
        "tanglish": ["flash light on", "torch podu", "kai vilakku", "light eriyanum"],
        "hinglish": ["torch jalao", "batti on karo", "flash light chalu", "andhera hai light"],
    },
    "sys.flight_mode": {
        "en": [
            "airplane toggle",
            "flight wireless off",
            "travel plane mode",
            "disable cellular radios",
            "aeroplane mode",
        ],
        "ta": ["விமான மோடு", "பிளைட் பயன்முறை", "நெட்வொர்க் நிறுத்த", "ஏரோபிளேன் மோடு"],
        "hi": ["एयरप्लेन मोड", "फ़्लाइट मोड सेटिंग", "जहाज़ मोड", "सिग्नल बंद मोड"],
        "tanglish": [
            "aeroplane mode podu",
            "plane travel mode",
            "flight settings",
            "network off mode",
        ],
        "hinglish": [
            "jahaj mode lagao",
            "aeroplane mode chalu",
            "flight setting",
            "signal band travel",
        ],
    },
    "sys.mobile_data": {
        "en": [
            "cellular internet switch",
            "4g 5g mobile data",
            "turn sim data on",
            "phone internet toggle",
            "mobile net",
        ],
        "ta": ["மொபைல் நெட்", "சிம் டேட்டா ஆன்", "இன்டர்நெட் டேட்டா", "நெட் இயக்க"],
        "hi": ["मोबाइल इंटरनेट", "सिम डेटा चालू", "नेट ऑन करना", "डेटा नेटवर्क"],
        "tanglish": ["sim net on", "data podu", "mobile internet vai", "net work aaganum"],
        "hinglish": ["sim data chalu", "net chalao phone", "mobile internet lagao", "4g data on"],
    },
    "sys.language": {
        "en": [
            "phone system language",
            "switch UI language",
            "change menu language",
            "add regional language",
            "display language",
        ],
        "ta": ["போன் மொழி மாற்ற", "தமிழ் மொழி வைக்க", "சிஸ்டம் லாங்குவேஜ்", "மெனு மொழி"],
        "hi": ["फ़ोन की भाषा", "हिंदी भाषा चुनना", "मेनू भाषा बदलना", "सिस्टम लैंग्वेज"],
        "tanglish": [
            "phone language maathu",
            "tamil menu vai",
            "bashai change panna",
            "system lang",
        ],
        "hinglish": [
            "phone bhasha badlo",
            "hindi menu lagao",
            "language set karna",
            "english se hindi",
        ],
    },
    "sys.battery_saver": {
        "en": [
            "save battery life",
            "low power mode",
            "extend battery charge",
            "power saving switch",
            "conserve battery",
        ],
        "ta": ["பேட்டரி சேமிக்க", "பவர் சேவர் மோடு", "சார்ஜ் நிக்க", "குறைந்த சக்தி"],
        "hi": ["बैटरी बचाना", "पावर सेवर मोड", "चार्ज ज्यादा चले", "कम बैटरी मोड"],
        "tanglish": [
            "charge sikiram pogudhu",
            "power saver podu",
            "battery save panna",
            "low power",
        ],
        "hinglish": [
            "battery jaldi khatam",
            "power saver lagao",
            "charge bachana hai",
            "low battery mode",
        ],
    },
    "sys.app_notifications_off": {
        "en": [
            "mute app alerts",
            "stop noisy notifications",
            "block alerts from app",
            "disable app bell",
            "quiet one app",
        ],
        "ta": ["ஆப் நோட்டிபிகேஷன் நிறுத்த", "அறிவிப்புகளை முடக்க", "சத்தம் நிறுத்த", "மெசேஜ் அலர்ட் ஆஃப்"],
        "hi": ["ऐप अलर्ट बंद", "बार-बार नोटिफिकेशन रोकना", "सूचना बंद करना", "साइलेंट ऐप"],
        "tanglish": [
            "app alert stop",
            "notification off panna",
            "thollai message vendam",
            "mute alerts",
        ],
        "hinglish": [
            "app ki awaaz band",
            "notification rokna hai",
            "alert mute karna",
            "faltu message band",
        ],
    },
    "wa.font_size": {
        "en": [
            "whatsapp chat letters",
            "bigger whatsapp text",
            "resize whatsapp messages",
            "chat font size",
            "whatsapp reading size",
        ],
        "ta": ["வாட்ஸ்அப் எழுத்து அளவு", "அரட்டை எழுத்து பெரிதாக்க", "வாட்ஸ்அப் மெசேஜ் சைஸ்", "சாட் எழுத்து"],
        "hi": ["व्हाट्सएप चैट अक्षर", "मैसेज का फ़ॉन्ट बड़ा", "व्हाट्सएप लिखावट", "चैट साइज"],
        "tanglish": [
            "wa chat text perusa",
            "whatsapp message letters",
            "chat font kootu",
            "wa letters big",
        ],
        "hinglish": [
            "whatsapp message bade",
            "chat akshar size",
            "wa text zoom",
            "likhavat badi wa",
        ],
    },
    "wa.send_photo": {
        "en": [
            "send gallery image whatsapp",
            "share picture in chat",
            "attach photo to friend",
            "whatsapp camera photo",
            "send image",
        ],
        "ta": ["வாட்ஸ்அப் போட்டோ அனுப்ப", "படம் ஷேர் பண்ண", "கேலரி படம் அனுப்ப", "நண்பருக்கு போட்டோ"],
        "hi": ["व्हाट्सएप फोटो भेजना", "गैलरी से तस्वीर भेजना", "चैट में फोटो", "पिक्चर शेयर"],
        "tanglish": ["wa photo anuppu", "gallery pic share", "padam anuppanum", "chat photo send"],
        "hinglish": [
            "whatsapp pe photo bhejna",
            "tasveer bhejo chat",
            "gallery se pic",
            "photo send wa",
        ],
    },
    "wa.video_call": {
        "en": [
            "whatsapp video chat",
            "face to face call",
            "start camera call",
            "video calling friend",
            "see person call",
        ],
        "ta": ["வாட்ஸ்அப் வீடியோ கால்", "முகம் பார்த்து பேச", "வீடியோ அழைப்பு", "கேமரா கால்"],
        "hi": ["व्हाट्सएप वीडियो कॉल", "चेहरा देखकर बात", "वीडियो पर कॉल", "कैमरा कॉल"],
        "tanglish": ["face paathu pesa", "wa video call podu", "video ring panna", "camera call"],
        "hinglish": [
            "shakal dekh ke baat",
            "whatsapp pe video call",
            "video milao",
            "camera call karo",
        ],
    },
    "wa.voice_call": {
        "en": [
            "whatsapp audio call",
            "free internet voice call",
            "ring contact whatsapp",
            "talk over whatsapp",
            "voice calling",
        ],
        "ta": ["வாட்ஸ்அப் வாய்ஸ் கால்", "ஆடியோ அழைப்பு", "பேச கால் பண்ண", "சாதாரண வாட்ஸ்அப் கால்"],
        "hi": ["व्हाट्सएप ऑडियो कॉल", "आवाज़ कॉल करना", "फ़ोन लगाना व्हाट्सएप", "वॉइस कॉलिंग"],
        "tanglish": ["wa audio call", "free call wa", "pesa call podu", "voice ring whatsapp"],
        "hinglish": [
            "wa pe phone milao",
            "audio call whatsapp",
            "baat karni hai wa",
            "voice call lagao",
        ],
    },
    "wa.voice_message": {
        "en": [
            "record audio note",
            "send voice clip",
            "hold mic whatsapp",
            "speak message instead typing",
            "voice note",
        ],
        "ta": ["வாய்ஸ் மெசேஜ் அனுப்ப", "பேசி அனுப்ப", "ஆடியோ குறிப்பு", "மைக் அழுத்தி பேச"],
        "hi": ["आवाज़ रिकॉर्ड भेजना", "वॉइस नोट", "बोलकर मैसेज", "माइक दबाकर भेजना"],
        "tanglish": ["pesi anuppa wa", "voice clip send", "mic record pannu", "type vendam pesu"],
        "hinglish": ["bol ke bhejna wa", "awaaz record karo", "voice note bhejo", "mic se message"],
    },
    "wa.notification_tone": {
        "en": [
            "whatsapp alert tone",
            "change message ding",
            "whatsapp ringtone sound",
            "custom notification melody",
            "message sound",
        ],
        "ta": ["வாட்ஸ்அப் நோட்டிபிகேஷன் சத்தம்", "மெசேஜ் டோன் மாற்ற", "அலர்ட் இசை", "வாட்ஸ்அப் ரிங் சவுண்ட்"],
        "hi": ["व्हाट्सएप मैसेज टोन", "घंटी की ध्वनि बदलना", "अलर्ट आवाज़ व्हाट्सएप", "नोटिफिकेशन साउंड"],
        "tanglish": [
            "wa message sound maathu",
            "alert ring tone",
            "ting sound change",
            "wa notify tune",
        ],
        "hinglish": [
            "wa message ki awaaz",
            "whatsapp tone badlo",
            "alert tune change",
            "message bajta hai",
        ],
    },
    "wa.chat_wallpaper": {
        "en": [
            "chat background picture",
            "whatsapp wallpaper color",
            "change conversation theme",
            "background design",
            "chat theme",
        ],
        "ta": ["அரட்டை பின்னணி", "வால்பேப்பர் மாற்ற", "வாட்ஸ்அப் பேக்கிரவுண்ட்", "சாட் தீம்"],
        "hi": ["चैट बैकग्राउंड बदलना", "व्हाट्सएप वॉलपेपर", "चैट का रंग", "थीम बैकग्राउंड"],
        "tanglish": [
            "chat background maathu",
            "wa wallpaper vai",
            "screen back photo",
            "chat colour",
        ],
        "hinglish": [
            "chat peeche photo",
            "wa wallpaper badlo",
            "background rang",
            "chat theme lagao",
        ],
    },
    "wa.block_contact": {
        "en": [
            "block spam number",
            "stop unknown sender",
            "ban contact whatsapp",
            "block unwanted person",
            "silence scammer",
        ],
        "ta": ["நம்பரை பிளாக் செய்ய", "தொல்லை ஆளை தடுக்க", "ஸ்பேம் பிளாக்", "மெசேஜ் வராமல் தடுக்க"],
        "hi": ["अनजान नंबर ब्लॉक", "धोखाधड़ी नंबर रोकना", "व्हाट्सएप में ब्लॉक", "परेशान करने वाला रोकना"],
        "tanglish": [
            "scam number block",
            "thollai nambar thadu",
            "unknown contact block",
            "message vara koodadhu",
        ],
        "hinglish": [
            "faltu number band",
            "spam ko block karo",
            "anjean aadmi roko",
            "wa block karna",
        ],
    },
    "wa.profile_photo": {
        "en": [
            "change whatsapp DP",
            "update display picture",
            "my profile photo",
            "set new avatar",
            "whatsapp DP",
        ],
        "ta": ["வாட்ஸ்அப் டிபி மாற்ற", "என் புரொபைல் படம்", "முகப்பு போட்டோ", "புதிய டிபி வைக்க"],
        "hi": ["व्हाट्सएप डीपी बदलना", "मेरी प्रोफ़ाइल फोटो", "चेहरा तस्वीर लगाना", "नई डीपी सेट"],
        "tanglish": ["wa dp maathu", "profile pic vai", "ennoda photo maathu", "new dp podu"],
        "hinglish": [
            "meri wa dp badlo",
            "profile tasveer lagao",
            "nayi photo dp",
            "apna photo change",
        ],
    },
    "wa.view_status": {
        "en": [
            "check whatsapp status",
            "view friend updates",
            "status stories tab",
            "watch status clips",
            "family status",
        ],
        "ta": ["வாட்ஸ்அப் ஸ்டேட்டஸ் பார்க்க", "நண்பர்கள் அப்டேட்", "ஸ்டேட்டஸ் வீடியோ", "புதிய நிலை பார்க்க"],
        "hi": ["व्हाट्सएप स्टेटस देखना", "दोस्तों की अपडेट", "स्टोरी देखना", "नया स्टेटस"],
        "tanglish": ["friend status paaka", "wa updates open", "status video paaru", "status tab"],
        "hinglish": ["status dekhna hai wa", "dosto ki story", "naye updates wa", "status kholo"],
    },
    "yt.search": {
        "en": [
            "find youtube video",
            "look up song youtube",
            "search youtube clips",
            "play searched video",
            "youtube search bar",
        ],
        "ta": ["யூடியூப் வீடியோ தேட", "பாடல் தேடி பார்க்க", "சமையல் வீடியோ தேட", "யூடியூப் சர்ச்"],
        "hi": ["यूट्यूब पर वीडियो खोजना", "गाना ढूँढना यूट्यूब", "भजन सर्च यूट्यूब", "रेसिपी वीडियो ढूँढना"],
        "tanglish": [
            "yt-la song thedu",
            "youtube video search",
            "bhajan cooking paaka",
            "video find pannu",
        ],
        "hinglish": [
            "youtube pe gana khojo",
            "video dhundo yt",
            "search karna youtube",
            "bhajan lagao yt",
        ],
    },
    "yt.captions": {
        "en": [
            "enable youtube subtitles",
            "show words on video",
            "closed captions toggle",
            "CC button youtube",
            "video subtitles",
        ],
        "ta": ["வீடியோ சப்டைட்டில்", "எழுத்துக்கள் காட்ட", "யூடியூப் கேப்ஷன்", "சிசி ஆன் செய்ய"],
        "hi": ["वीडियो पर उपशीर्षक", "सबटाइटल चालू यूट्यूब", "लिखे शब्द दिखाना", "कैप्शन ऑन"],
        "tanglish": [
            "video subtitle podu",
            "cc on panna yt",
            "words bottom-la kaatu",
            "captions show",
        ],
        "hinglish": [
            "video ke neeche likha",
            "yt subtitle chalu",
            "caption dikhao",
            "cc dabana hai",
        ],
    },
    "yt.subscribe": {
        "en": [
            "follow youtube channel",
            "subscribe button video",
            "save channel updates",
            "join channel youtube",
            "subscribe creator",
        ],
        "ta": ["சேனல் சப்ஸ்கிரைப்", "புதிய வீடியோ வர", "சேனலில் சேர", "சப்ஸ்கிரைப் அழுத்த"],
        "hi": ["यूट्यूब चैनल फॉलो", "सदस्यता लेना चैनल", "नए वीडियो पाना", "चैनल सब्सक्राइब"],
        "tanglish": [
            "channel join panna",
            "subscribe podu yt",
            "indha channel venum",
            "new video notification",
        ],
        "hinglish": [
            "channel jodna yt",
            "subscribe dabao",
            "roz video chahiye",
            "channel pakka karo",
        ],
    },
    "phone.call_contact": {
        "en": [
            "dial phone contact",
            "ring someone saved",
            "call family member",
            "place telephone call",
            "open dialer contacts",
        ],
        "ta": ["நபருக்கு கால் செய்ய", "தொலைபேசி அழைப்பு", "பெயர் தேடி பேச", "டயலர் கால்"],
        "hi": ["सेव नंबर पर कॉल", "फ़ोन मिलाना", "नाम ढूँढकर कॉल", "बात करने के लिए फ़ोन"],
        "tanglish": ["saved name call", "dial panna phone", "veetuku call podu", "contact ring"],
        "hinglish": ["ghar pe phone lagao", "naam se call", "contact milana", "dialer se baat"],
    },
    "contacts.save_number": {
        "en": [
            "add phone contact",
            "store new mobile number",
            "create contact card",
            "save caller name",
            "new contact entry",
        ],
        "ta": ["புதிய நம்பர் சேமிக்க", "பெயருடன் எண் சேர்க்க", "கான்டாக்ட் சேவ்", "நம்பர் பதிவு"],
        "hi": ["नया नंबर सेव करना", "नाम डालकर फ़ोन जोड़ना", "संपर्क बनाना", "नंबर लिखकर रखना"],
        "tanglish": [
            "puthu number save",
            "peru pottu number vai",
            "contact add pannu",
            "phonebook save",
        ],
        "hinglish": [
            "naya number likhna",
            "naam save karna phone",
            "contact banana",
            "diary me dalo",
        ],
    },
    "camera.selfie": {
        "en": [
            "front camera photo",
            "capture selfie picture",
            "snap face photo",
            "switch camera front",
            "take picture self",
        ],
        "ta": ["செல்பி எடுக்க", "முன் கேமரா படம்", "என்னை போட்டோ எடுக்க", "கேமரா திருப்ப"],
        "hi": ["सेल्फी खींचना", "आगे वाले कैमरे से फोटो", "खुद की तस्वीर", "फ्रंट कैमरा"],
        "tanglish": ["mun camera photo", "selfie edu", "en padam edukanum", "front cam click"],
        "hinglish": ["aage camera se pic", "khud ki photo", "selfie lelo", "front camera kholo"],
    },
    "photos.share_to_whatsapp": {
        "en": [
            "forward gallery photo whatsapp",
            "export picture to chat",
            "photos app share",
            "send saved photo",
            "share album item",
        ],
        "ta": ["படத்தொகுப்பிலிருந்து அனுப்ப", "கேலரி போட்டோ வாட்ஸ்அப்", "சேமித்த படம் ஷேர்", "ஃபோட்டோஸ் ஆப்"],
        "hi": ["गैलरी से व्हाट्सएप भेजना", "पुरानी तस्वीर शेयर", "फोटो ऐप से भेजना", "एल्बम फोटो"],
        "tanglish": [
            "photos app-la irundhu wa",
            "old pic share wa",
            "gallery photo send",
            "share button wa",
        ],
        "hinglish": [
            "purani photo wa bhejo",
            "gallery wali pic",
            "photos se share",
            "album se bhejna",
        ],
    },
    "maps.directions": {
        "en": [
            "find route maps",
            "navigation directions place",
            "map path to destination",
            "travel route guide",
            "how to reach",
        ],
        "ta": ["வழி காட்ட மேப்ஸ்", "ரூட் பார்க்க", "இடம் செல்லும் வழி", "கூகுள் மேப் வழி"],
        "hi": ["रास्ता देखना मैप्स", "कैसे पहुँचना है रास्ता", "गूगल मैप दिशा", "सफर का रास्ता"],
        "tanglish": [
            "map-la vazhi paaru",
            "route open panna",
            "destination directions",
            "place eppadi poganum",
        ],
        "hinglish": [
            "rasta dikhao maps",
            "kaise jaye jagah",
            "google map chalu",
            "direction batao",
        ],
    },
    "play.update_apps": {
        "en": [
            "update outdated apps",
            "play store app updates",
            "upgrade phone applications",
            "install new versions",
            "update all apps",
        ],
        "ta": ["ஆப் அப்டேட் செய்ய", "பிளே ஸ்டோர் புதுப்பிக்க", "எல்லா ஆப்களும் அப்டேட்", "புதிய பதிப்பு"],
        "hi": ["ऐप अपडेट करना", "प्ले स्टोर से नया वर्जन", "सभी ऐप ताजा करना", "अपडेट लगाओ"],
        "tanglish": [
            "apps update podu",
            "playstore-la update",
            "ellam latest aaku",
            "new version install",
        ],
        "hinglish": [
            "sabhi app update karo",
            "play store kholo update",
            "naya version dalo",
            "app purana ho gaya",
        ],
    },
    "sys.captions_size": {
        "en": [
            "larger screen captions",
            "subtitle font size",
            "accessibility caption style",
            "bigger phone subtitles",
            "text under videos",
        ],
        "ta": ["சப்டைட்டில் எழுத்து பெரிதாக்க", "கேப்ஷன் அளவு", "வீடியோ கீழ் எழுத்து", "அணுகல்தன்மை சப்டைட்டில்"],
        "hi": ["कैप्शन अक्षर बड़ा", "सबटाइटल फ़ॉन्ट साइज", "पहुंच कैप्शन सेटिंग", "बड़े अक्षर उपशीर्षक"],
        "tanglish": [
            "caption letters perusa",
            "subtitle text size",
            "accessibility captions",
            "chinna subtitle perusa",
        ],
        "hinglish": [
            "caption size bada karo",
            "subtitle ke akshar",
            "video likhavat badi",
            "accessibility caption",
        ],
    },
}

_BUCKET_FRAMES: dict[str, list[str]] = {
    "en": [
        "How do I {stem}",
        "Help me {stem}",
        "Show me how to {stem}",
        "Can you guide me to {stem}",
        "Where is the option for {stem}",
        "Please help with {stem}",
        "I want to {stem}",
        "Walk me through {stem}",
        "Steps for {stem}",
        "Guide me on {stem}",
        "Quick way to {stem}",
        "Tell me where to tap for {stem}",
    ],
    "ta": [
        "எப்படி {stem}",
        "தயவுசெய்து {stem} உதவுங்கள்",
        "{stem} வழி காட்டுங்கள்",
        "{stem} எங்கே உள்ளது",
        "நான் {stem} வேண்டும்",
        "{stem} எப்படி செய்வது",
        "படிப்படியாக {stem} சொல்லுங்கள்",
        "{stem} உதவி செய்யுங்கள்",
        "{stem} செட்டிங் காட்டு",
        "{stem} கற்றுக்கொடுங்கள்",
        "இப்போது {stem} உதவு",
        "சரியான இடம் {stem}",
    ],
    "hi": [
        "कैसे {stem}",
        "कृपया {stem} में मदद करें",
        "{stem} का तरीका बताइए",
        "{stem} कहाँ मिलेगा",
        "मुझे {stem} है",
        "{stem} सिखाइए",
        "कदम दर कदम {stem} बताओ",
        "{stem} के लिए कहाँ दबाएँ",
        "अभी {stem} दिखाओ",
        "{stem} सेटिंग खोलो",
        "{stem} समझाइए",
        "आसानी से {stem}",
    ],
    "tanglish": [
        "epdi {stem}",
        "konjam {stem} help pannunga",
        "{stem} vazhi kaatu",
        "{stem} enga irukku",
        "enakku {stem} venum",
        "{stem} step by step sollu",
        "please {stem} pannanum",
        "{stem} setting open pannu",
        "eppadi {stem} seiyuradhu",
        "inga {stem} tap pannanum",
        "seekiram {stem} sollu",
        "simple-a {stem}",
    ],
    "hinglish": [
        "kaise {stem}",
        "thoda {stem} madad karo",
        "{stem} ka rasta dikhao",
        "{stem} kahan milega",
        "mujhe {stem} hai",
        "step by step {stem} batao",
        "please {stem} karna hai",
        "{stem} wala option kholo",
        "abhi {stem} sikhao",
        "kahan dabana hai {stem}",
        "aasaan tarika {stem}",
        "jaldi {stem} bataiye",
    ],
}


def _norm_key(s: str) -> str:
    return re.sub(r"\s+", " ", s.strip().lower())


def _safe_candidate(s: str) -> bool:
    return bool(s.strip()) and not is_runtime_placeholder(s) and detect_pii_reason(s) is None


def expand_task_utterances(
    task: SeedTask,
    *,
    per_bucket: int = 10,
) -> dict[str, list[str]]:
    """
    Generate >= `per_bucket` synthetic utterances per bucket (EN, TA, HI, Tanglish, Hinglish)
    for `task`, strictly excluding every original held-out utterance in `task.utterances`
    so zero eval leakage occurs. Never touches UI menu labels.
    """
    held_out_raw = [
        *task.utterances.en,
        *task.utterances.ta,
        *task.utterances.hi,
        *task.utterances.tanglish,
        *task.utterances.hinglish,
    ]
    held_out_norm = {_norm_key(u) for u in held_out_raw if u.strip()}

    topic_map = _TASK_CONCEPTS.get(task.id, {})
    goal_words = re.sub(r"\([^)]*\)", "", task.goal_en).strip().lower()
    app_label = task.app.replace("_", " ")

    out: dict[str, list[str]] = {b: [] for b in BUCKETS}
    for bucket in BUCKETS:
        stems = list(topic_map.get(bucket, []))
        if not stems:
            stems = [goal_words, f"{app_label} {goal_words}"]
        seen: set[str] = set()
        candidates: list[str] = []

        # Combine each stem with frames + standalone stems until we clear per_bucket safely
        for frame in _BUCKET_FRAMES[bucket]:
            for stem in stems:
                phrase = frame.format(stem=stem).strip()
                k = _norm_key(phrase)
                if k in held_out_norm or k in seen or not _safe_candidate(phrase):
                    continue
                seen.add(k)
                candidates.append(phrase)
                if len(candidates) >= per_bucket:
                    break
            if len(candidates) >= per_bucket:
                break

        # Ensure standalone diverse stems / goal fallbacks are also present up to per_bucket
        if len(candidates) < per_bucket:
            for stem in [*stems, goal_words]:
                k = _norm_key(stem)
                if k not in held_out_norm and k not in seen and _safe_candidate(stem):
                    seen.add(k)
                    candidates.append(stem)
                if len(candidates) >= per_bucket:
                    break

        out[bucket] = candidates[:per_bucket]

    return out


async def populate_synthetic_utterances(
    db: AsyncSession,
    *,
    seed_path: Path = DEFAULT_SEED_PATH,
    per_bucket: int = 10,
) -> int:
    """
    Write expanded synthetic_utterances_json onto matching seed/human destinations.
    Strictly preserves NavEdge UI labels & never writes held-out seed utterances as synthetic.
    """
    seed = load_kb_seed(seed_path)
    by_task_id = {t.id: expand_task_utterances(t, per_bucket=per_bucket) for t in seed.tasks}
    res = await db.execute(
        select(NavDestinationRow).where(NavDestinationRow.seed_task_id.is_not(None))
    )
    updated = 0
    for dest in res.scalars().all():
        if dest.seed_task_id and dest.seed_task_id in by_task_id:
            dest.synthetic_utterances_json = json.dumps(
                by_task_id[dest.seed_task_id], ensure_ascii=False
            )
            updated += 1
    await db.flush()
    return updated
