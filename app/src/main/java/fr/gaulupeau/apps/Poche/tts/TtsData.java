package fr.gaulupeau.apps.Poche.tts;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.Set;

public class TtsData {

    public static final String SAMSUNG_TTS_PACKAGE = "com.samsung.SMT";
    public static final String GOOGLE_TTS_PACKAGE = "com.google.android.tts";

    private static final long ENGINE_INIT_TIMEOUT_MS = 4000L;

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
        String shortCode;
        int quality;
        Locale locale;
        DisplayName engineInfo;
    }

    private static final String TAG = TtsData.class.getSimpleName();

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<Runnable> pendingCallbacks = new ArrayList<>();

    private int numberOfEngines;
    private int numberOfInitializedEngines;

    private final List<DisplayName> engines = new ArrayList<>();
    private final Map<String, List<DisplayName>> languagesByEngine = new HashMap<>();
    private final Map<String, Map<String, List<VoiceInfo>>> voicesByEngineAndLanguage = new HashMap<>();

    private boolean initializing;
    private boolean initialized;

    public boolean isInitialized() {
        return initialized;
    }

    public List<DisplayName> getEngines() {
        return engines;
    }

    public List<DisplayName> getLanguagesForEngine(String engineName) {
        List<DisplayName> langs = languagesByEngine.get(engineName);
        return langs != null ? langs : Collections.emptyList();
    }

    public List<VoiceInfo> getVoices(String engineName, String language) {
        Map<String, List<VoiceInfo>> byLang = voicesByEngineAndLanguage.get(engineName);
        if (byLang == null) return Collections.emptyList();
        List<VoiceInfo> voices = byLang.get(language);
        return voices != null ? voices : Collections.emptyList();
    }

    public VoiceInfo findVoice(String engineName, String voiceName) {
        if (TextUtils.isEmpty(voiceName)) return null;

        if (!TextUtils.isEmpty(engineName)) {
            Map<String, List<VoiceInfo>> byLang = voicesByEngineAndLanguage.get(engineName);
            if (byLang != null) {
                for (List<VoiceInfo> voiceList : byLang.values()) {
                    for (VoiceInfo info : voiceList) {
                        if (voiceName.equals(info.name)) {
                            return info;
                        }
                    }
                }
            }
        }

        for (Map<String, List<VoiceInfo>> byLang : voicesByEngineAndLanguage.values()) {
            for (List<VoiceInfo> voiceList : byLang.values()) {
                for (VoiceInfo info : voiceList) {
                    if (voiceName.equals(info.name)) {
                        return info;
                    }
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
        final boolean[] probeHandled = {false};

        final Runnable onProbeDone = () -> {
            if (probeHandled[0]) return;
            probeHandled[0] = true;

            List<TextToSpeech.EngineInfo> engineInfos = null;
            TextToSpeech probeTts = probeRef[0];
            if (probeTts != null) {
                try {
                    engineInfos = probeTts.getEngines();
                } catch (Exception e) {
                    Log.w(TAG, "init() getEngines() failed", e);
                } finally {
                    probeTts.shutdown();
                }
            }

            List<DisplayName> discoveredEngines = collectEngines(appContext, engineInfos);
            if (discoveredEngines.isEmpty()) {
                Log.w(TAG, "init() no TTS engines found");
                finishInitialization();
                return;
            }

            engines.clear();
            engines.addAll(discoveredEngines);
            numberOfEngines = engines.size();
            numberOfInitializedEngines = 0;

            for (DisplayName engineInfo : engines) {
                Log.d(TAG, "init() querying engine: " + engineInfo.name + " (" + engineInfo.displayName + ")");
                queryEngineVoices(appContext, engineInfo);
            }
        };

        mainHandler.postDelayed(onProbeDone, ENGINE_INIT_TIMEOUT_MS);

        probeRef[0] = new TextToSpeech(appContext, status -> mainHandler.post(() -> {
            mainHandler.removeCallbacks(onProbeDone);
            onProbeDone.run();
        }));
    }

    private List<DisplayName> collectEngines(Context context, List<TextToSpeech.EngineInfo> engineInfos) {
        List<DisplayName> result = new ArrayList<>();
        Set<String> seenPackages = new HashSet<>();

        if (engineInfos != null) {
            for (TextToSpeech.EngineInfo info : engineInfos) {
                if (info == null || TextUtils.isEmpty(info.name) || seenPackages.contains(info.name)) {
                    continue;
                }
                seenPackages.add(info.name);
                String label = getShortEngineLabel(info.name, info.label);
                result.add(new DisplayName(info.name, label));
            }
        }

        // Explicitly check Samsung TTS in case getEngines() omitted it on One UI
        if (!seenPackages.contains(SAMSUNG_TTS_PACKAGE)) {
            PackageManager pm = context.getPackageManager();
            try {
                ApplicationInfo appInfo = pm.getApplicationInfo(SAMSUNG_TTS_PACKAGE, 0);
                CharSequence labelSeq = pm.getApplicationLabel(appInfo);
                String label = getShortEngineLabel(
                        SAMSUNG_TTS_PACKAGE,
                        labelSeq != null ? labelSeq.toString() : "Samsung TTS");
                result.add(new DisplayName(SAMSUNG_TTS_PACKAGE, label));
                seenPackages.add(SAMSUNG_TTS_PACKAGE);
                Log.d(TAG, "collectEngines() explicitly added " + SAMSUNG_TTS_PACKAGE);
            } catch (PackageManager.NameNotFoundException ignored) {
                Log.d(TAG, "collectEngines() " + SAMSUNG_TTS_PACKAGE + " not installed");
            }
        }

        // Put Samsung TTS first, then sort alphabetically
        Collections.sort(result, (a, b) -> {
            boolean aSamsung = SAMSUNG_TTS_PACKAGE.equals(a.name);
            boolean bSamsung = SAMSUNG_TTS_PACKAGE.equals(b.name);
            if (aSamsung != bSamsung) return aSamsung ? -1 : 1;
            return a.displayName.compareToIgnoreCase(b.displayName);
        });

        return result;
    }

    private void queryEngineVoices(Context appContext, DisplayName engineInfo) {
        final TextToSpeech[] ttsRef = new TextToSpeech[1];
        final boolean[] handled = {false};

        final Runnable finishEngine = () -> {
            if (handled[0]) return;
            handled[0] = true;

            TextToSpeech engineTts = ttsRef[0];
            if (engineTts != null) {
                engineTts.shutdown();
            }

            numberOfInitializedEngines++;
            if (numberOfInitializedEngines >= numberOfEngines) {
                finishInitialization();
            }
        };

        final Runnable timeoutTask = () -> {
            Log.w(TAG, "queryEngineVoices() timeout waiting for " + engineInfo.name);
            finishEngine.run();
        };

        mainHandler.postDelayed(timeoutTask, ENGINE_INIT_TIMEOUT_MS);

        ttsRef[0] = new TextToSpeech(appContext, status -> mainHandler.post(() -> {
            if (handled[0]) return;
            mainHandler.removeCallbacks(timeoutTask);
            handled[0] = true;

            TextToSpeech engineTts = ttsRef[0];
            try {
                if (status == TextToSpeech.SUCCESS && engineTts != null) {
                    Set<Voice> voices = engineTts.getVoices();
                    if (voices != null) {
                        extractEngineVoices(engineInfo, voices);
                    }
                } else {
                    Log.w(TAG, "queryEngineVoices() failed for " + engineInfo.name + ", status=" + status);
                }
            } catch (Exception e) {
                Log.w(TAG, "queryEngineVoices() error for " + engineInfo.name, e);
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

    private void extractEngineVoices(DisplayName engineInfo, Set<Voice> voices) {
        Map<String, List<VoiceInfo>> byLang = voicesByEngineAndLanguage.get(engineInfo.name);
        if (byLang == null) {
            byLang = new HashMap<>();
            voicesByEngineAndLanguage.put(engineInfo.name, byLang);
        }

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
            voiceInfo.shortCode = shortenVoiceCode(voice.getName());
            voiceInfo.quality = voice.getQuality();
            voiceInfo.locale = locale;

            List<VoiceInfo> langVoices = byLang.get(iso3Lang);
            if (langVoices == null) {
                langVoices = new ArrayList<>();
                byLang.put(iso3Lang, langVoices);
            }
            langVoices.add(voiceInfo);
        }
    }

    private void finishInitialization() {
        String deviceIso3Lang = getIso3LanguageSafe(Locale.getDefault());
        languagesByEngine.clear();

        List<DisplayName> nonEmptyEngines = new ArrayList<>();
        for (DisplayName engine : engines) {
            Map<String, List<VoiceInfo>> byLang = voicesByEngineAndLanguage.get(engine.name);
            if (byLang == null || byLang.isEmpty()) {
                continue;
            }
            nonEmptyEngines.add(engine);

            List<DisplayName> engineLangs = new ArrayList<>(byLang.size());
            for (String language : byLang.keySet()) {
                String displayLanguage = new Locale(language).getDisplayLanguage();
                if (TextUtils.isEmpty(displayLanguage)) {
                    displayLanguage = language;
                }
                engineLangs.add(new DisplayName(language, displayLanguage));
            }

            // Put device default language first, then alphabetical
            Collections.sort(engineLangs, (a, b) -> {
                boolean aDevice = a.name.equals(deviceIso3Lang);
                boolean bDevice = b.name.equals(deviceIso3Lang);
                if (aDevice != bDevice) return aDevice ? -1 : 1;
                return a.displayName.compareToIgnoreCase(b.displayName);
            });
            languagesByEngine.put(engine.name, engineLangs);

            for (List<VoiceInfo> langVoices : byLang.values()) {
                Collections.sort(langVoices, (a, b) -> {
                    int countryCmp = a.countryDetails.compareToIgnoreCase(b.countryDetails);
                    if (countryCmp != 0) return countryCmp;
                    int qualityCmp = Integer.compare(b.quality, a.quality);
                    if (qualityCmp != 0) return qualityCmp;
                    return a.name.compareToIgnoreCase(b.name);
                });

                boolean multipleVoices = langVoices.size() > 1;
                for (int i = 0; i < langVoices.size(); i++) {
                    VoiceInfo info = langVoices.get(i);
                    info.displayName = buildVoiceDisplayName(info, multipleVoices ? (i + 1) : -1);
                }
            }
        }

        engines.clear();
        engines.addAll(nonEmptyEngines);

        initialized = true;
        initializing = false;
        Log.d(TAG, "finishInitialization() engines=" + engines.size());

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

    private static String getShortEngineLabel(String packageName, String fullLabel) {
        if (SAMSUNG_TTS_PACKAGE.equals(packageName)) {
            return "Samsung";
        }
        if (GOOGLE_TTS_PACKAGE.equals(packageName)) {
            return "Google";
        }
        if (TextUtils.isEmpty(fullLabel)) {
            return packageName;
        }
        return fullLabel.length() > 20 ? fullLabel.substring(0, 20).trim() : fullLabel;
    }

    private static String shortenVoiceCode(String voiceName) {
        if (TextUtils.isEmpty(voiceName)) return "";
        String cleaned = voiceName
                .replace("-local", "")
                .replace("-network", "");
        return cleaned.length() > 18 ? cleaned.substring(0, 18) : cleaned;
    }

    private static String buildVoiceDisplayName(VoiceInfo info, int voiceNumber) {
        StringBuilder sb = new StringBuilder();

        String langName = info.locale.getDisplayLanguage();
        if (TextUtils.isEmpty(langName)) {
            langName = info.language;
        }
        sb.append(langName);

        if (!TextUtils.isEmpty(info.countryDetails)) {
            sb.append(" (").append(info.countryDetails).append(")");
        }

        sb.append(" - ");
        if (voiceNumber > 0) {
            sb.append("Voz ").append(voiceNumber).append(" (").append(info.shortCode);
        } else {
            sb.append("(").append(info.shortCode);
        }

        String qualityLabel = getQualityLabel(info.quality);
        if (qualityLabel != null) {
            sb.append(", ").append(qualityLabel);
        }
        sb.append(") [").append(info.engineInfo.displayName).append("]");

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
