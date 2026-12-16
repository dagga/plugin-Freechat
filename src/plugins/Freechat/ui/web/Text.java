/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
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
		if(parameters.length % 2 != 0)
			throw new IllegalArgumentException("Parameters come in pairs: " + key);
		// The values are put in the parts of the text, which are not read again: a value, such
		// as a nickname, may itself contain "${...}", which must stay as it is.
		List<String> parts = parts(key);
		StringBuilder result = new StringBuilder();
		for(int i = 0; i < parts.size(); i++) {
			String part = parts.get(i);
			if(i % 2 == 0) {
				result.append(part);
			} else {
				String value = parameter(part, parameters);
				result.append(value != null ? value : "${" + part + "}");
			}
		}
		return result.toString();
	}

	/**
	 * @return The text of the key cut at its parameters: its pieces of text at the even indexes,
	 *     and between them, at the odd indexes, the names of the parameters. A page puts each
	 *     parameter in its own element this way, such as a name in a {@code <bdi>}. The key
	 *     itself if it has no text.
	 */
	static List<String> parts(String key) {
		String text = TEXTS.getProperty(key);
		List<String> parts = new ArrayList<String>();
		if(text == null) {
			parts.add(key);
			return parts;
		}
		int start = 0;
		for(int open = text.indexOf("${"); open >= 0; open = text.indexOf("${", start)) {
			int close = text.indexOf('}', open);
			if(close < 0)
				break;
			parts.add(text.substring(start, open));
			parts.add(text.substring(open + 2, close));
			start = close + 1;
		}
		parts.add(text.substring(start));
		return parts;
	}

	/** @return The value of a parameter among the pairs, or null if it has none. */
	static String parameter(String name, String[] parameters) {
		for(int i = 0; i < parameters.length; i += 2) {
			if(parameters[i].equals(name))
				return parameters[i + 1];
		}
		return null;
	}
}
