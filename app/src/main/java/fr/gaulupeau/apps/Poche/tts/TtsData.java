package fr.gaulupeau.apps.Poche.tts;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.Set;

public class TtsData {

    public static class DisplayName implements Comparable<DisplayName> {
        String name;
        String displayName;

        DisplayName() {}

        DisplayName(String name, String displayName) {
            this.name = name;
            this.displayName = displayName;
        }

        @Override
        public int compareTo(@NonNull DisplayName another) {
            return this.displayName.compareToIgnoreCase(another.displayName);
        }
    }

    public static class VoiceInfo extends DisplayName {
        String language;
        String countryDetails;
        DisplayName engineInfo;
    }

    private static final String TAG = TtsData.class.getSimpleName();

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<Runnable> pendingCallbacks = new ArrayList<>();

    private int numberOfEngines;
    private int numberOfInitializedEngines;

    private final Map<String, List<VoiceInfo>> voicesByLanguage = new HashMap<>();
    private List<DisplayName> languages = new ArrayList<>();

    private boolean initializing;
    private boolean initialized;

    public boolean isInitialized() {
        return initialized;
    }

    public List<DisplayName> getLanguages() {
        return languages;
    }

    public List<VoiceInfo> getVoicesByLanguage(String language) {
        return voicesByLanguage.get(language);
    }

    public VoiceInfo findVoice(String engineName, String voiceName) {
        if (TextUtils.isEmpty(voiceName)) return null;

        for (List<VoiceInfo> voiceList : voicesByLanguage.values()) {
            for (VoiceInfo info : voiceList) {
                if (voiceName.equals(info.name)
                        && (TextUtils.isEmpty(engineName) || engineName.equals(info.engineInfo.name))) {
                    return info;
                }
            }
        }
        return null;
    }

    public void init(Context context, Runnable onInitializedCallback) {
        if (initialized) {
            if (onInitializedCallback != null) {
                mainHandler.post(onInitializedCallback);
            }
            return;
        }

        if (onInitializedCallback != null) {
            pendingCallbacks.add(onInitializedCallback);
        }

        if (initializing) return;
        initializing = true;

        Log.d(TAG, "init()");

        final Context appContext = context.getApplicationContext();
        final TextToSpeech[] probeRef = new TextToSpeech[1];
        probeRef[0] = new TextToSpeech(appContext, status -> mainHandler.post(() -> {
            List<TextToSpeech.EngineInfo> engineInfos = null;
            TextToSpeech probeTts = probeRef[0];
            if (probeTts != null) {
                try {
                    engineInfos = probeTts.getEngines();
                } finally {
                    probeTts.shutdown();
                }
            }

            if (engineInfos == null || engineInfos.isEmpty()) {
                Log.w(TAG, "init() no TTS engines found");
                finishInitialization();
                return;
            }

            numberOfEngines = engineInfos.size();
            numberOfInitializedEngines = 0;

            for (TextToSpeech.EngineInfo engine : engineInfos) {
                DisplayName engineInfo = new DisplayName(
                        engine.name,
                        TextUtils.isEmpty(engine.label) ? engine.name : engine.label);

                Log.d(TAG, "init() querying engine: " + engineInfo.name + " (" + engineInfo.displayName + ")");
                queryEngineVoices(appContext, engineInfo);
            }
        }));
    }

    private void queryEngineVoices(Context appContext, DisplayName engineInfo) {
        final TextToSpeech[] ttsRef = new TextToSpeech[1];
        ttsRef[0] = new TextToSpeech(appContext, status -> mainHandler.post(() -> {
            TextToSpeech engineTts = ttsRef[0];
            try {
                if (status == TextToSpeech.SUCCESS && engineTts != null) {
                    Set<Voice> voices = engineTts.getVoices();
                    if (voices != null) {
                        for (Voice voice : voices) {
                            if (voice.isNetworkConnectionRequired()) continue;

                            Set<String> features = voice.getFeatures();
                            if (features != null
                                    && features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) {
                                continue;
                            }

                            Locale locale = voice.getLocale();
                            if (locale == null) continue;

                            String iso3Lang = getIso3LanguageSafe(locale);
                            if (TextUtils.isEmpty(iso3Lang)) continue;

                            VoiceInfo voiceInfo = new VoiceInfo();
                            voiceInfo.name = voice.getName();
                            voiceInfo.engineInfo = engineInfo;
                            voiceInfo.language = iso3Lang;
                            voiceInfo.countryDetails = locale.getDisplayCountry();
                            voiceInfo.displayName = buildVoiceDisplayName(engineInfo, locale, voice);

                            List<VoiceInfo> langVoices = voicesByLanguage.get(iso3Lang);
                            if (langVoices == null) {
                                langVoices = new ArrayList<>();
                                voicesByLanguage.put(iso3Lang, langVoices);
                            }
                            langVoices.add(voiceInfo);
                        }
                    }
                } else {
                    Log.w(TAG, "queryEngineVoices() failed for " + engineInfo.name + ", status=" + status);
                }
            } finally {
                if (engineTts != null) {
                    engineTts.shutdown();
                }
            }

            numberOfInitializedEngines++;
            if (numberOfInitializedEngines >= numberOfEngines) {
                finishInitialization();
            }
        }), engineInfo.name);
    }

    private void finishInitialization() {
        languages = new ArrayList<>(voicesByLanguage.size());
        for (String language : voicesByLanguage.keySet()) {
            String displayLanguage = new Locale(language).getDisplayLanguage();
            if (TextUtils.isEmpty(displayLanguage)) {
                displayLanguage = language;
            }
            languages.add(new DisplayName(language, displayLanguage));
        }
        Collections.sort(languages);

        for (List<VoiceInfo> voices : voicesByLanguage.values()) {
            Collections.sort(voices);
        }

        initialized = true;
        initializing = false;
        Log.d(TAG, "finishInitialization() languages=" + languages.size());

        List<Runnable> callbacks = new ArrayList<>(pendingCallbacks);
        pendingCallbacks.clear();
        for (Runnable callback : callbacks) {
            callback.run();
        }
    }

    private static String getIso3LanguageSafe(Locale locale) {
        try {
            String iso3 = locale.getISO3Language();
            if (!TextUtils.isEmpty(iso3)) {
                return iso3;
            }
        } catch (MissingResourceException ignored) {
        }
        return locale.getLanguage();
    }

    private static String buildVoiceDisplayName(DisplayName engineInfo, Locale locale, Voice voice) {
        StringBuilder sb = new StringBuilder();
        sb.append(engineInfo.displayName);

        String country = locale.getDisplayCountry();
        if (!TextUtils.isEmpty(country)) {
            sb.append(" (").append(country).append(")");
        } else {
            String langTag = locale.toLanguageTag();
            if (!TextUtils.isEmpty(langTag)) {
                sb.append(" (").append(langTag).append(")");
            }
        }

        sb.append(": ").append(voice.getName());

        String qualityLabel = getQualityLabel(voice.getQuality());
        if (qualityLabel != null) {
            sb.append(" [").append(qualityLabel).append("]");
        }

        return sb.toString();
    }

    private static String getQualityLabel(int quality) {
        if (quality >= Voice.QUALITY_VERY_HIGH) {
            return "Very High";
        } else if (quality >= Voice.QUALITY_HIGH) {
            return "High";
        } else if (quality >= Voice.QUALITY_NORMAL) {
            return "Normal";
        } else if (quality >= Voice.QUALITY_LOW) {
            return "Low";
        } else if (quality >= Voice.QUALITY_VERY_LOW) {
            return "Very Low";
        }
        return null;
    }

}
