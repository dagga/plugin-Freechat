/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */

/* Live updates of the room page of Freechat, which works without this script too.
 *
 * Fred serves its web interface with a Content-Security-Policy which allows the scripts of the
 * node itself when JavaScript is enabled in the settings of fproxy, and only those: this file is
 * served by the plugin, and the page includes it only if fproxy allows scripts.
 *
 * Every few seconds, it asks the node for the events of the room after the seq of the last one
 * it shows, adds the new lines to the log, replaces the lines of the messages whose state
 * changed, and renews the topic, the members and the presence. When the node says so, it
 * reloads the page instead. The HTML it receives was built and escaped by the node:
 * this script only inserts it. It also shows the times in the local time zone. */
(function() {
	'use strict';

	var POLL_MILLIS = 3000;
	var ERROR_POLL_MILLIS = 15000;

	var log = document.getElementById('freechat-log');
	var lines = document.getElementById('freechat-lines');
	if(!log || !lines || !window.XMLHttpRequest)
		return;
	var eventsPath = log.getAttribute('data-events');
	var room = log.getAttribute('data-room');
	var seq = log.getAttribute('data-seq');
	var session = log.getAttribute('data-session');

	function pad(n) {
		return n < 10 ? '0' + n : '' + n;
	}

	/* Shows the times of the lines in the local time zone, instead of UTC. */
	function localTimes(root) {
		var times = root.querySelectorAll('.freechat-time[data-time]');
		for(var i = 0; i < times.length; i++) {
			var date = new Date(parseInt(times[i].getAttribute('data-time'), 10));
			if(isNaN(date.getTime()))
				continue;
			times[i].textContent = '[' + pad(date.getHours()) + ':' + pad(date.getMinutes()) + ']';
			times[i].setAttribute('title', date.toString());
			times[i].removeAttribute('data-time');
		}
	}

	/* Elements made from HTML built and escaped by the node. */
	function fragment(html) {
		var holder = document.createElement('div');
		holder.innerHTML = html;
		return holder;
	}

	function replaceContent(id, html) {
		var element = document.getElementById(id);
		if(element && typeof html === 'string') {
			element.innerHTML = html;
			localTimes(element);
		}
	}

	/* A reload would lose the line being typed: it is kept for the reloaded page. */
	function keepInput() {
		var input = document.querySelector('#freechat-input input[name=line]');
		try {
			if(input && input.value && window.sessionStorage)
				window.sessionStorage.setItem('freechat-line-' + room, input.value);
		} catch(e) {
			// No storage: the line is lost, as without this script.
		}
	}

	function restoreInput() {
		var input = document.querySelector('#freechat-input input[name=line]');
		try {
			var kept = window.sessionStorage
				? window.sessionStorage.getItem('freechat-line-' + room) : null;
			if(kept !== null) {
				window.sessionStorage.removeItem('freechat-line-' + room);
				if(input && !input.value)
					input.value = kept;
			}
		} catch(e) {
			// No storage.
		}
	}

	function apply(events) {
		if(events.reload) {
			keepInput();
			window.location.reload();
			return false;
		}
		var added = fragment(events.lines || '');
		localTimes(added);
		while(added.firstChild) {
			var line = added.firstChild;
			added.removeChild(line);
			if(line.nodeType !== 1)
				continue;
			// A message whose state changed replaces its line; an update of a message which
			// the page does not show is dropped.
			var old = line.id ? document.getElementById(line.id) : null;
			if(old)
				old.parentNode.replaceChild(line, old);
			else if(!line.getAttribute('data-update'))
				lines.appendChild(line);
		}
		replaceContent('freechat-topic', events.topic);
		replaceContent('freechat-members', events.members);
		replaceContent('freechat-presence', events.presence);
		seq = String(events.seq);
		return true;
	}

	function poll() {
		var request = new XMLHttpRequest();
		request.open('GET', eventsPath + '?room=' + encodeURIComponent(room) + '&after='
			+ encodeURIComponent(seq) + '&session=' + encodeURIComponent(session));
		request.onload = function() {
			var next = ERROR_POLL_MILLIS;
			if(request.status === 200) {
				try {
					if(!apply(JSON.parse(request.responseText)))
						return;
					next = POLL_MILLIS;
				} catch(e) {
					// An answer which cannot be read: try again later.
				}
			}
			window.setTimeout(poll, next);
		};
		request.onerror = function() {
			window.setTimeout(poll, ERROR_POLL_MILLIS);
		};
		request.send();
	}

	restoreInput();
	localTimes(document);
	var note = document.getElementById('freechat-time-note');
	if(note && note.getAttribute('data-local'))
		note.textContent = note.getAttribute('data-local');
	// The page reloads by itself only for browsers without this script.
	var autoRefresh = document.getElementById('freechat-auto-refresh');
	if(autoRefresh)
		autoRefresh.style.display = 'none';
	window.setTimeout(poll, POLL_MILLIS);
})();
