/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

/**
 * A request of the transport which is still running: an insert, a fetch or a lookup.
 *
 * The room engine cancels its requests when a member leaves a room, when the user switches to
 * another identity and when Freechat terminates, so that fred does not keep working for nothing.
 */
public interface Cancellable {

	/**
	 * Stops the request. Once this returns, its callback is never called. Does nothing if the
	 * request has already finished or was already cancelled.
	 */
	void cancel();
}
