import { useState } from "react";
import type { KeyboardEvent } from "react";
import type { RawResponse } from "../api/client";
import { ErrorBox, JsonView, Section, useAction } from "../components/common";
import { parseConsoleRequest } from "../lib/consoleRequest";
import { addToHistory, loadHistory, saveHistory } from "../lib/history";
import type { PageProps } from "./PageProps";

function examples(collection: string): string[] {
  return [
    "GET /v1/collections",
    `GET /v1/collections/${collection}`,
    `POST /v1/collections/${collection}/search\n{\n  "mode": "keyword",\n  "text": "apple",\n  "k": 5\n}`,
    "GET /actuator/info",
  ];
}

export function ConsolePage({ client, collection }: PageProps) {
  const [text, setText] = useState("GET /v1/collections");
  const [response, setResponse] = useState<RawResponse | null>(null);
  const [history, setHistory] = useState<string[]>(loadHistory);
  const action = useAction();

  async function send() {
    const result = await action.run(async () => {
      const r = parseConsoleRequest(text);
      return client.raw(r.method, r.path, r.body);
    });
    if (result) {
      setResponse(result);
      const next = addToHistory(history, text);
      setHistory(next);
      saveHistory(next);
    }
  }

  function keyDown(e: KeyboardEvent<HTMLTextAreaElement>) {
    if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) {
      e.preventDefault();
      void send();
    }
  }

  const ok = response !== null && response.status >= 200 && response.status < 300;
  return (
    <div className="console">
      <Section
        title="Request"
        actions={
          <button type="button" className="primary" onClick={() => void send()} disabled={action.busy}>
            Send (Ctrl+Enter)
          </button>
        }
      >
        <p className="muted">
          First line: <code>METHOD /path</code> (GET, PUT, POST, DELETE under /v1/ or /actuator/). Then an optional JSON
          body. The API key of the header is sent with the request.
        </p>
        <textarea
          className="code"
          rows={14}
          value={text}
          spellCheck={false}
          onChange={(e) => setText(e.target.value)}
          onKeyDown={keyDown}
          aria-label="Request"
        />
        <ErrorBox error={action.error} />
        <h3>Examples</h3>
        <ul className="plain">
          {examples(collection?.name ?? "docs").map((x) => (
            <li key={x}>
              <button type="button" className="link mono" onClick={() => setText(x)}>
                {x.split("\n")[0]}
              </button>
            </li>
          ))}
        </ul>
        {history.length > 0 && (
          <>
            <h3>History</h3>
            <ul className="plain">
              {history.map((h) => (
                <li key={h}>
                  <button type="button" className="link mono" onClick={() => setText(h)}>
                    {h.split("\n")[0]}
                    {h.includes("\n") ? " …" : ""}
                  </button>
                </li>
              ))}
            </ul>
          </>
        )}
      </Section>
      <Section title={response ? `Response: ${response.status} in ${response.millis.toFixed(0)} ms` : "Response"}>
        {response ? (
          <div className={ok ? undefined : "bad-status"}>
            <JsonView value={response.body} />
          </div>
        ) : (
          <p className="muted">Send a request to see the response.</p>
        )}
      </Section>
    </div>
  );
}
