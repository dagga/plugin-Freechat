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
 * this script only inserts it. It also shows the times in the local time zone.
 *
 * The new lines come in the order of the events. A page loaded anew shows the messages by time,
 * where a message which arrived late may come earlier: the order may differ after a reload.
 *
 * If the node cannot answer, it asks again later, less and less often, up to every two
 * minutes; while the page is hidden, it asks every 30 seconds only. */
(function() {
	'use strict';

	var POLL_MILLIS = 3000;
	var HIDDEN_POLL_MILLIS = 30000;
	var MAX_RETRY_MILLIS = 120000;
	var REQUEST_TIMEOUT_MILLIS = 20000;
	/* A line kept for a reload older than this is not restored: it belongs to another visit. */
	var KEPT_LINE_MILLIS = 5 * 60000;

	var log = document.getElementById('freechat-log');
	var lines = document.getElementById('freechat-lines');
	if(!log || !lines || !window.XMLHttpRequest || !window.JSON)
		return;
	var eventsPath = log.getAttribute('data-events');
	var room = log.getAttribute('data-room');
	var seq = log.getAttribute('data-seq');
	var session = log.getAttribute('data-session');
	var maxLines = parseInt(log.getAttribute('data-max-lines'), 10) || 400;
	var retryMillis = POLL_MILLIS;
	var timer = null;
	/* The request which waits for its answer, or null. */
	var pending = null;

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

	/* The new name of a member wherever the page shows it: the names have the ID as title. */
	function rename(id, name) {
		var nicks = document.querySelectorAll('.freechat-nick');
		for(var i = 0; i < nicks.length; i++) {
			if(nicks[i].getAttribute('title') === id)
				nicks[i].textContent = name;
		}
	}

	/* A reload would lose the line being typed: it is kept for the reloaded page. */
	function keepInput() {
		var input = document.querySelector('#freechat-input input[name=line]');
		try {
			if(input && input.value && window.sessionStorage) {
				window.sessionStorage.setItem('freechat-line-' + room,
					JSON.stringify({ time: new Date().getTime(), line: input.value }));
			}
		} catch(e) {
			// No storage: the line is lost, as without this script.
		}
	}

	function restoreInput() {
		var input = document.querySelector('#freechat-input input[name=line]');
		try {
			var kept = window.sessionStorage
				? window.sessionStorage.getItem('freechat-line-' + room) : null;
			if(kept === null)
				return;
			window.sessionStorage.removeItem('freechat-line-' + room);
			kept = JSON.parse(kept);
			if(input && !input.value && kept && typeof kept.line === 'string'
					&& new Date().getTime() - kept.time < KEPT_LINE_MILLIS)
				input.value = kept.line;
		} catch(e) {
			// No storage, or a value of an older version: nothing to restore.
		}
	}

	/* Applies an answer. The seq advances only once all of it is applied; a line already shown,
	 * which has the same ID, is replaced rather than shown twice. */
	function apply(events) {
		if(events.reload) {
			keepInput();
			window.location.reload();
			return false;
		}
		if(typeof events.lines === 'string') {
			var added = fragment(events.lines);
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
			while(lines.children.length > maxLines)
				lines.removeChild(lines.firstElementChild || lines.children[0]);
		}
		var renames = events.renames || [];
		for(var i = 0; i < renames.length; i++)
			rename(renames[i].id, renames[i].name);
		replaceContent('freechat-topic', events.topic);
		replaceContent('freechat-members', events.members);
		replaceContent('freechat-presence', events.presence);
		seq = String(events.seq);
		return true;
	}

	function schedule(millis) {
		if(timer !== null)
			window.clearTimeout(timer);
		timer = window.setTimeout(poll, document.hidden ? Math.max(millis, HIDDEN_POLL_MILLIS)
			: millis);
	}

	/* The node did not answer, or cannot now: ask again later, less and less often. */
	function retry() {
		pending = null;
		retryMillis = Math.min(retryMillis * 2, MAX_RETRY_MILLIS);
		schedule(retryMillis);
	}

	function poll() {
		timer = null;
		if(pending !== null)
			return;
		var request = pending = new XMLHttpRequest();
		request.open('GET', eventsPath + '?room=' + encodeURIComponent(room) + '&after='
			+ encodeURIComponent(seq) + '&session=' + encodeURIComponent(session));
		request.timeout = REQUEST_TIMEOUT_MILLIS;
		request.onload = function() {
			if(request.status !== 200)
				return retry();
			var events;
			try {
				events = JSON.parse(request.responseText);
			} catch(e) {
				return retry();
			}
			var applied;
			try {
				applied = apply(events);
			} catch(e) {
				// Applied in part: the seq did not advance, and the lines come again.
				return retry();
			}
			if(!applied)
				return; // Reloading.
			pending = null;
			retryMillis = POLL_MILLIS;
			schedule(POLL_MILLIS);
		};
		request.onerror = retry;
		request.ontimeout = retry;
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
	// Back on the page: ask at once rather than at the end of the slow wait.
	document.addEventListener('visibilitychange', function() {
		if(!document.hidden && timer !== null)
			schedule(0);
	});
	// The browser goes to another page, for example because a line was sent, which may take some
	// seconds: an answer which asks for a reload meanwhile would cancel that, and show the line
	// as if it was not sent. If the browser stays on this page after all, ask again later.
	window.addEventListener('beforeunload', function() {
		if(pending !== null)
			pending.abort();
		pending = null;
		schedule(REQUEST_TIMEOUT_MILLIS);
	});
	schedule(POLL_MILLIS);
})();
