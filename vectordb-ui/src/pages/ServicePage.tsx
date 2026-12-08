import { useEffect, useState } from "react";
import { ErrorBox, JsonView, Section, useAction } from "../components/common";
import type { PageProps } from "./PageProps";

export function ServicePage({ client, info }: PageProps) {
  const [health, setHealth] = useState<string | null>(null);
  const action = useAction();

  async function check() {
    const h = await action.run(() => client.health());
    setHealth(h?.status ?? null);
  }

  useEffect(() => {
    void check();
    // Checked once when the page opens; the button checks again.
  }, []);

  const service = info?.vectordb;
  const rows: [string, string][] = service
    ? [
        ["Version", info?.build?.version ?? "unknown"],
        ["Durability", service.durability],
        ["API key required", service.authentication ? "yes" : "no"],
        ["Largest batch", `${service.limits.maxBatch.toLocaleString()} records`],
        ["Largest k", service.limits.maxK.toLocaleString()],
        ["Largest request", `${(service.limits.maxRequestBytes / (1 << 20)).toFixed(0)} MiB`],
      ]
    : [];

  return (
    <>
      <Section
        title="Health"
        actions={
          <button type="button" onClick={() => void check()} disabled={action.busy}>
            Check
          </button>
        }
      >
        <p className={health === "UP" ? "ok" : "error"}>{health ?? "unknown"}</p>
        <ErrorBox error={action.error} />
      </Section>
      <Section title="Settings">
        {service ? (
          <table>
            <tbody>
              {rows.map(([k, v]) => (
                <tr key={k}>
                  <th>{k}</th>
                  <td>{v}</td>
                </tr>
              ))}
            </tbody>
          </table>
        ) : (
          <JsonView value={info ?? "not loaded"} />
        )}
        <p className="muted">
          API documentation: <a href="/swagger-ui.html">/swagger-ui.html</a>
        </p>
      </Section>
    </>
  );
}
