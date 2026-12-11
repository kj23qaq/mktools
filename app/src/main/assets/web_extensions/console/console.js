(() => {
  const page = window.wrappedJSObject;
  const consoleObject = page.console;

  function report(level, values, source, line) {
    const text = values.map((value) => {
      try {
        if (value && typeof value === "object" && typeof value.stack === "string") {
          return `${value.name || "Error"}: ${value.message || ""}\n${value.stack}`;
        }
        if (typeof value === "string") {
          return value;
        }
        const serialized = JSON.stringify(value);
        return serialized === undefined ? String(value) : serialized;
      } catch (_) {
        try {
          return String(value);
        } catch (_) {
          return "[unavailable]";
        }
      }
    }).join(" ");

    browser.runtime.sendMessage({
      type: "console",
      level,
      message: text,
      source: source || page.location.href,
      line: Number(line) || 0,
    }).catch(() => undefined);
  }

  function locationFromStack(stack) {
    const match = /(https?:\/\/.*?):(\d+):\d+/.exec(stack || "");
    return match ? { source: match[1], line: Number(match[2]) } : {};
  }

  function probeWebGl(contextName) {
    try {
      const canvas = page.document.createElement("canvas");
      const context = canvas.getContext(contextName);
      if (!context) {
        return { available: false };
      }
      return {
        available: true,
        version: context.getParameter(context.VERSION),
        renderer: context.getParameter(context.RENDERER),
        maxTextureSize: context.getParameter(context.MAX_TEXTURE_SIZE),
        extensionCount: context.getSupportedExtensions()?.length || 0,
      };
    } catch (error) {
      return { available: false, error: String(error) };
    }
  }

  try {
    report("info", [JSON.stringify({
      type: "browser-capabilities",
      userAgent: page.navigator.userAgent,
      wasm: typeof page.WebAssembly !== "undefined",
      wasmStreaming: typeof page.WebAssembly?.instantiateStreaming === "function",
      webgl2: probeWebGl("webgl2"),
      webgl1: probeWebGl("webgl"),
    })], page.location.href, 0);
  } catch (error) {
    report("error", [`Capability probe failed: ${String(error)}`], page.location.href, 0);
  }

  window.addEventListener("webglcontextlost", (event) => {
    const canvas = event.target?.id ? `canvas#${event.target.id}` : "canvas";
    report(
      "error",
      [`WebGL context lost on ${canvas}`, event.statusMessage || "No status message"],
      page.location.href,
      0,
    );
  }, true);
  window.addEventListener("webglcontextcreationerror", (event) => {
    const canvas = event.target?.id ? `canvas#${event.target.id}` : "canvas";
    report(
      "error",
      [`WebGL context creation failed on ${canvas}`, event.statusMessage || "No status message"],
      page.location.href,
      0,
    );
  }, true);
  window.addEventListener("webglcontextrestored", (event) => {
    const canvas = event.target?.id ? `canvas#${event.target.id}` : "canvas";
    report("warn", [`WebGL context restored on ${canvas}`], page.location.href, 0);
  }, true);

  ["log", "info", "warn", "error", "debug", "trace", "dir", "assert"].forEach((level) => {
    const original = consoleObject[level];
    if (typeof original !== "function") {
      return;
    }
    const replacement = exportFunction(function (...values) {
      let result;
      try {
        result = original.call(consoleObject, ...values);
      } catch (error) {
        const message = String(error);
        if (!/permission denied|securityerror/i.test(message)) {
          throw error;
        }
        report("warn", [`Native console forwarding failed: ${message}`]);
      }

      if (level !== "assert" || !values[0]) {
        const reportedValues = level === "assert" ? values.slice(1) : values;
        const location = locationFromStack(new page.Error().stack);
        report(level, reportedValues, location.source, location.line);
      }
      return result;
    }, page, { allowCrossOriginArguments: true });
    Object.defineProperty(consoleObject, level, {
      configurable: true,
      writable: true,
      value: replacement,
    });
  });

  window.addEventListener("error", (event) => {
    const message = event.message || event.error?.message || "Script error";
    report("error", [message], event.filename || page.location.href, event.lineno);
  });

  window.addEventListener("unhandledrejection", (event) => {
    const reason = event.reason;
    const message = reason && reason.stack
      ? `${reason.message || String(reason)}\n${reason.stack}`
      : String(reason);
    const location = locationFromStack(reason && reason.stack);
    report("error", [`Unhandled promise rejection: ${message}`], location.source, location.line);
  });
})();
