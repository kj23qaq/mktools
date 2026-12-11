const NATIVE_APP = "com.mktools.console";

function reportToApp(message) {
  browser.runtime.sendNativeMessage(NATIVE_APP, message).catch((error) => {
    console.error("Could not send diagnostics to the app", error);
  });
}

browser.runtime.onMessage.addListener((message) => {
  if (!message || message.type !== "console") {
    return undefined;
  }
  return browser.runtime.sendNativeMessage(NATIVE_APP, message).catch((error) => {
    console.error("Could not send console message to the app", error);
  });
});

const gameHosts = {
  urls: ["https://mk48.io/*", "https://*.mk48.io/*"],
};

if (browser.webRequest && browser.webRequest.onBeforeRequest) {
  browser.webRequest.onBeforeRequest.addListener((details) => {
    reportToApp({
      type: "network",
      event: "start",
      requestId: details.requestId,
      url: details.url,
      method: details.method,
      resourceType: details.type,
      timestamp: details.timeStamp,
    });
  }, gameHosts);

  browser.webRequest.onCompleted.addListener((details) => {
    reportToApp({
      type: "network",
      event: "complete",
      requestId: details.requestId,
      url: details.url,
      method: details.method,
      resourceType: details.type,
      statusCode: details.statusCode,
      fromCache: details.fromCache,
      timestamp: details.timeStamp,
    });
  }, gameHosts);

  browser.webRequest.onErrorOccurred.addListener((details) => {
    reportToApp({
      type: "network",
      event: "error",
      requestId: details.requestId,
      url: details.url,
      method: details.method,
      resourceType: details.type,
      error: details.error,
      timestamp: details.timeStamp,
    });
  }, gameHosts);

  browser.webRequest.onBeforeRedirect.addListener((details) => {
    reportToApp({
      type: "network",
      event: "redirect",
      requestId: details.requestId,
      url: details.url,
      redirectUrl: details.redirectUrl,
      statusCode: details.statusCode,
      timestamp: details.timeStamp,
    });
  }, gameHosts);

  browser.webRequest.onHeadersReceived.addListener((details) => {
    const contentType = details.responseHeaders
      ?.find((header) => header.name.toLowerCase() === "content-type")
      ?.value;
    reportToApp({
      type: "network",
      event: "headers",
      requestId: details.requestId,
      url: details.url,
      statusCode: details.statusCode,
      contentType: contentType || "",
      timestamp: details.timeStamp,
    });
  }, gameHosts, ["responseHeaders"]);
} else {
  reportToApp({
    type: "capability",
    supported: false,
    message: "GeckoView WebExtension webRequest API is unavailable",
  });
}
