/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

/** Writes JSON strings, the only JSON values which need care. */
final class Json {

	private Json() {}

	/**
	 * @return The text as a JSON string, with its quotes. Besides what JSON requires, it escapes
	 *     {@code < > &} and the line separators U+2028 and U+2029, so that the string stays
	 *     harmless wherever it ends up.
	 */
	static String string(String text) {
		StringBuilder json = new StringBuilder(text.length() + 16).append('"');
		for(int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			switch(c) {
				case '"':
					json.append("\\\"");
					break;
				case '\\':
					json.append("\\\\");
					break;
				case '\n':
					json.append("\\n");
					break;
				case '\r':
					json.append("\\r");
					break;
				case '\t':
					json.append("\\t");
					break;
				default:
					if(c < 0x20 || c == '<' || c == '>' || c == '&' || c == '\u2028'
							|| c == '\u2029')
						json.append(String.format("\\u%04x", (int) c));
					else
						json.append(c);
			}
		}
		return json.append('"').toString();
	}
}
