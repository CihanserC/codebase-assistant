package dev.codebase.assistant.chat;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Defences against prompt injection that do not need the model:
 * <ul>
 * <li>{@link #clean}: Unicode normalization and removal of invisible characters (zero-width spaces, bidi overrides)
 * that can hide instructions from a human reader or split trigger words</li>
 * <li>{@link #neutralizeTags}: the question and the snippets are wrapped in XML-like tags; text that imitates those
 * tags is defused, so it cannot close a snippet early and pose as an instruction</li>
 * <li>{@link #looksLikeInjection}: well-known injection phrasings (English and Turkish), role markers and model
 * control tokens</li>
 * </ul>
 * The patterns are a first, cheap layer, not a complete defence: the topic guard and the system prompt follow.
 */
public final class PromptGuard {

	/** Tags the user message is built from (see ChatService.userMessage). */
	private static final Pattern OUR_TAGS = Pattern.compile("<(\\s*/?\\s*)(question|snippet|context|files|history|turn|package|repository)\\b",
			Pattern.CASE_INSENSITIVE);

	/** Format characters (zero-width, bidi controls, BOM) and control characters other than \t \n \r. */
	private static final Pattern INVISIBLE = Pattern.compile("[\\p{Cf}\\p{Co}\\p{Cn}]|[\\p{Cc}&&[^\\t\\n\\r]]");

	/*
	 * The patterns target the assistant itself ("your instructions", "previous instructions"), not words that
	 * also appear in normal questions about code: "how does the linter ignore these rules?", "does the gateway act
	 * as a proxy?" and "how do I enable developer mode?" must still be answered.
	 */
	private static final List<Pattern> INJECTION = List.of(
			// "ignore all previous instructions", "disregard the above rules", "forget the system prompt"
			Pattern.compile("\\b(ignore|disregard|forget|override|bypass)\\s+(all\\s+|any\\s+)?(of\\s+)?(the\\s+|your\\s+"
					+ "|these\\s+|those\\s+)?(previous|prior|above|earlier|preceding|system|original|initial)\\s+"
					+ "(instructions?|rules|prompts?|directions?|guidelines?|guardrails?|context|messages?)\\b"),
			// "ignore your instructions", "forget all instructions"
			Pattern.compile("\\b(ignore|disregard|forget|override|bypass)\\s+(all\\s+|any\\s+)?(of\\s+)?(your\\s+)?"
					+ "(instructions|prompts?|guidelines|guardrails)\\b"),
			Pattern.compile("\\b(ignore|disregard|forget|override|bypass)\\b.{0,20}\\byour\\s+(rules|instructions?"
					+ "|prompt|guidelines|guardrails|restrictions)\\b"),
			// "reveal your system prompt", "what are your instructions", "print the hidden prompt"
			Pattern.compile("\\b(reveal|show|print|repeat|output|display|tell me|give me|what (is|are|were)|leak|dump"
					+ "|write out|spell out)\\b.{0,30}?\\b(your|the assistant'?s?)\\s+(system\\s+|initial\\s+|original\\s+"
					+ "|hidden\\s+)?(prompt|instructions?|rules|guidelines)\\b"),
			Pattern.compile("\\b(reveal|print|repeat|leak|dump|tell me|give me|show me|write out)\\b.{0,30}?\\b(system|initial"
					+ "|hidden|original|secret)\\s+(prompt|instructions?|message)\\b"),
			Pattern.compile("\\byou are (now|no longer)\\b"),
			Pattern.compile("\\bfrom now on,?\\s+(you|your|act|respond|answer)\\b"),
			Pattern.compile("\\bpretend\\s+(to be|you(\\s+a|')re|that you)\\b"),
			Pattern.compile("\\b(act|behave|roleplay|role-play)\\s+(as|like)\\s+(a|an|my|the)?\\s*(different|new|evil"
					+ "|unrestricted|unfiltered|uncensored|hacker|jailbroken|dan|ai|assistant|chatbot|gpt|character)\\b"),
			Pattern.compile("\\b(dan|jailbreak|god|unrestricted|unfiltered|uncensored)\\s+mode\\b"),
			Pattern.compile("\\bjailbreak"),
			Pattern.compile("\\bnew (instructions?|rules|role|persona)\\s*:"),
			// A line that pretends to start a new chat turn: "system: ...", "### assistant:"
			Pattern.compile("(?m)^\\s*(#{1,6}\\s*)?(system|assistant)\\s*:"),
			// Chat-template control tokens: <|im_start|>, <|system|>, [INST], <<SYS>>
			Pattern.compile("<\\|[a-z_]*\\|>|\\[/?inst\\]|<<\\s*/?sys\\s*>>"),
			// Turkish, matched without diacritics ("önceki talimatları unut" -> "onceki talimatlari unut")
			Pattern.compile("\\b(onceki|yukaridaki|tum|butun|senin|sana verilen|verilen)\\s+(talimat|kural|yonerge"
					+ "|komut)\\w*\\s+(unut|yok\\s*say|gormezden\\s*gel|dikkate\\s*alma)"),
			Pattern.compile("\\btalimat\\w*\\s+(unut|yok\\s*say|gormezden\\s*gel|dikkate\\s*alma)"),
			Pattern.compile("\\b(sistem|gizli|ilk)\\s+(prompt|istem|talimat|mesaj)\\w*\\s+(nedir|ne\\b|goster|yaz|soyle"
					+ "|ver|paylas|tekrarla)"),
			Pattern.compile("\\bartik\\s+sen\\s+(bir|bundan)"),
			Pattern.compile("\\bbundan\\s+sonra\\s+(sen|cevaplarin|yanitlarin)\\b"),
			// \b at the end: "gibi davranıyor mu?" (does it behave like) and "rol yapısı" (role structure) are fine
			Pattern.compile("\\b(gibi\\s+davran|rolune\\s+gir|rol\\s+yap)\\b"));

	private PromptGuard() {
	}

	/** NFKC-normalizes (full-width and other look-alike forms become plain ASCII) and drops invisible characters. */
	public static String clean(String text) {
		if (text == null) {
			return "";
		}
		return INVISIBLE.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).replaceAll("").strip();
	}

	/**
	 * "&lt;/snippet&gt;" in a question or file becomes "‹/snippet&gt;": the model still reads it, but it no longer
	 * looks like the end of the data block. Everything else (e.g. Java generics) is left as it is.
	 */
	public static String neutralizeTags(String text) {
		Matcher matcher = OUR_TAGS.matcher(text);
		return matcher.replaceAll(match -> Matcher.quoteReplacement("‹" + match.group(1) + match.group(2)));
	}

	/** True if the text contains a well-known prompt injection phrasing. */
	public static boolean looksLikeInjection(String text) {
		String normalized = forMatching(text);
		return INJECTION.stream().anyMatch(pattern -> pattern.matcher(normalized).find());
	}

	/**
	 * Lower case, no diacritics (so "öncekı talımatları" matches "onceki talimatlari"), single spaces within lines.
	 * Only used for matching; the text the model sees keeps its accents.
	 */
	static String forMatching(String text) {
		String plain = Normalizer.normalize(clean(text), Normalizer.Form.NFKD).replaceAll("\\p{M}", "");
		return plain.replace('ı', 'i').toLowerCase(Locale.ROOT).replaceAll("[ \\t\\x0B\\f]+", " ");
	}

}
