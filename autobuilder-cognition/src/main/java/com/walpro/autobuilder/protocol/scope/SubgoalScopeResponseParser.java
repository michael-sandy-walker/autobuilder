package com.walpro.autobuilder.protocol.scope;

import com.walpro.autobuilder.capability.api.ScopeReviewCapability;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class SubgoalScopeResponseParser implements com.walpro.autobuilder.port.ResponseParser<ScopeReviewCapability.Answer> {

    /**
     * An "out of scope" said with less than this is taken as "partly". The number goes no further: 59 of 62 replies said
     * 0.95, and asked in finer terms the model still did (2026-12-23).
     */
    static final double SURE = 0.80;

    private static final Pattern FIT = Pattern.compile("(?im)^\\s*Fit\\s*:\\s*(IN_SCOPE|PARTIAL|OUT_OF_SCOPE)\\s*$");
    private static final Pattern CONF = Pattern.compile("(?im)^\\s*Confidence\\s*:\\s*([0-9]+(?:[\\.,][0-9]+)?)\\s*$");
    private static final Pattern MSG = Pattern.compile("(?im)^\\s*Message\\s*:\\s*(.+)\\s*$");
    private static final Pattern BEST = Pattern.compile("(?im)^\\s*BestMatchingSubGoalId\\s*:\\s*(.+)\\s*$");

    public ScopeReviewCapability.Answer parse(String content) {
        if (content == null) return null;

        String fitToken = matchGroup(FIT, content);
        String confToken = matchGroup(CONF, content);
        String msg = matchGroup(MSG, content);
        String best = matchGroup(BEST, content);

        if (fitToken == null || confToken == null || msg == null || best == null) return null;

        double conf;
        try {
            conf = Double.parseDouble(confToken.trim().replace(',', '.'));
        } catch (Exception e) {
            conf = 0.0;
        }

        String message = msg.trim();
        String bestId = best.trim();
        if (bestId.equalsIgnoreCase("(none)") || bestId.isBlank()) {
            bestId = null;
        }
        return switch (fitToken.trim().toUpperCase(Locale.ROOT)) {
            case "IN_SCOPE" -> new ScopeReviewCapability.Within(message);
            case "OUT_OF_SCOPE" -> conf >= SURE ? new ScopeReviewCapability.Outside(message, bestId)
                    : new ScopeReviewCapability.Partly(message);
            default -> new ScopeReviewCapability.Partly(message);
        };
    }

    private static String matchGroup(Pattern p, String s) {
        Matcher m = p.matcher(s);
        return m.find() ? m.group(1) : null;
    }
}
