/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * The texts of the web interface, in English, all in {@code Text.en.properties} next to this
 * class. A text may have parameters, written {@code ${name}} as in fred's own translations, so
 * that the file can become a translation of fred's l10n later.
 *
 * The texts are plain text: the pages escape them, like every other text.
 */
final class Text {

	private static final String FILE = "Text.en.properties";

	private static final Properties TEXTS = load();

	private Text() {}

	private static Properties load() {
		Properties texts = new Properties();
		try(InputStream in = Text.class.getResourceAsStream(FILE)) {
			if(in == null)
				throw new IllegalStateException("Missing resource " + FILE);
			texts.load(new InputStreamReader(in, StandardCharsets.UTF_8));
		} catch(IOException e) {
			throw new IllegalStateException("Cannot read " + FILE, e);
		}
		return texts;
	}

	/** @return Whether the key has a text, for the tests. */
	static boolean has(String key) {
		return TEXTS.containsKey(key);
	}

	/**
	 * @param parameters Pairs of a parameter name and its value, which replaces {@code ${name}}.
	 * @return The text of the key, or the key itself if it has none, so that a missing text
	 *     shows where it is missing instead of breaking the page.
	 */
	static String get(String key, String... parameters) {
		String text = TEXTS.getProperty(key);
		if(text == null)
			return key;
		if(parameters.length % 2 != 0)
			throw new IllegalArgumentException("Parameters come in pairs: " + key);
		// One pass over the text: a value, such as a nickname, may itself contain "${...}",
		// which must stay as it is.
		StringBuilder result = new StringBuilder(text.length());
		int start = 0;
		for(int open = text.indexOf("${"); open >= 0; open = text.indexOf("${", start)) {
			int close = text.indexOf('}', open);
			if(close < 0)
				break;
			result.append(text, start, open);
			String value = parameter(text.substring(open + 2, close), parameters);
			result.append(value != null ? value : text.substring(open, close + 1));
			start = close + 1;
		}
		return result.append(text.substring(start)).toString();
	}

	private static String parameter(String name, String[] parameters) {
		for(int i = 0; i < parameters.length; i += 2) {
			if(parameters[i].equals(name))
				return parameters[i + 1];
		}
		return null;
	}
}
