// Minimal `browser.*` shim over Chrome's `chrome.*` APIs, covering only what content.js/
// popup.js/background.js actually use — not a general-purpose polyfill (see Mozilla's
// webextension-polyfill for that). Lets those three files be identical to the Safari extension's
// copies; only background.js's native-messaging host name differs between the two.
//
// Event-style APIs (onMessage, webNavigation.onCompleted, alarms.onAlarm) are aliased directly —
// Chrome's callback-based addListener signature is already what those call sites expect, since
// that's the convention Safari/Firefox's WebExtensions APIs were modeled on in the first place.
// Only the APIs that return a value need promisifying here.
"use strict";

if (typeof browser === "undefined") {
  self.browser = {
    runtime: {
      onMessage: chrome.runtime.onMessage,
      getURL: (path) => chrome.runtime.getURL(path),
      sendMessage: (message) =>
        new Promise((resolve, reject) => {
          chrome.runtime.sendMessage(message, (response) => {
            if (chrome.runtime.lastError) reject(new Error(chrome.runtime.lastError.message));
            else resolve(response);
          });
        }),
      sendNativeMessage: (application, message) =>
        new Promise((resolve, reject) => {
          chrome.runtime.sendNativeMessage(application, message, (response) => {
            if (chrome.runtime.lastError) reject(new Error(chrome.runtime.lastError.message));
            else resolve(response);
          });
        }),
    },
    tabs: {
      query: (queryInfo) =>
        new Promise((resolve) => chrome.tabs.query(queryInfo, resolve)),
      sendMessage: (tabId, message, options) =>
        new Promise((resolve, reject) => {
          const callback = (response) => {
            if (chrome.runtime.lastError) reject(new Error(chrome.runtime.lastError.message));
            else resolve(response);
          };
          if (options) chrome.tabs.sendMessage(tabId, message, options, callback);
          else chrome.tabs.sendMessage(tabId, message, callback);
        }),
    },
    storage: {
      session: {
        get: (key) => new Promise((resolve) => chrome.storage.session.get(key, resolve)),
        set: (items) => new Promise((resolve) => chrome.storage.session.set(items, resolve)),
        remove: (key) => new Promise((resolve) => chrome.storage.session.remove(key, resolve)),
      },
    },
    webNavigation: {
      onCompleted: chrome.webNavigation.onCompleted,
    },
    action: {
      setIcon: (details) => new Promise((resolve) => chrome.action.setIcon(details, resolve)),
    },
    alarms: {
      create: (name, info) => chrome.alarms.create(name, info),
      onAlarm: chrome.alarms.onAlarm,
    },
  };
}
