import { Braces } from "lucide-react";
import { AUTO_FIELDS, SUGGESTED_FIELDS, placeholdersIn } from "../utils/mergeFields";

// Per-recipient inputs are shown for up to this many recipients; above it, one value for everyone.
const MAX_ROWS = 100;

/**
 * Merge fields on a send screen: insert buttons, the values MiComm fills itself, and inputs for
 * the other fields (one value for everyone, optionally overridden per recipient).
 *
 * auto: { clubName, productName }; values / onChange: see buildMergePayload in utils/mergeFields.
 */
export default function MergeFieldsPanel({ subject, htmlBody, emails, auto, values, onChange, onInsert, target }) {
    const used = placeholdersIn(subject, htmlBody);
    const buttons = [...new Set([...SUGGESTED_FIELDS, ...used])];
    const usedAuto = used.filter((f) => AUTO_FIELDS.includes(f));
    const fields = used.filter((f) => !AUTO_FIELDS.includes(f));
    const perRecipient = emails.length > 1 && emails.length <= MAX_ROWS;

    function setAll(field, value) {
        onChange({ ...values, all: { ...values.all, [field]: value } });
    }

    function setOwn(email, field, value) {
        const key = email.toLowerCase();
        onChange({
            ...values,
            byEmail: { ...values.byEmail, [key]: { ...values.byEmail[key], [field]: value } },
        });
    }

    return (
        <div className="flex flex-col gap-3 p-4 border border-gray-200 rounded-xl bg-gray-50">
            <div className="flex flex-col gap-2">
                <p className="flex items-center gap-1.5 text-xs font-semibold text-gray-500 uppercase">
                    <Braces className="w-3.5 h-3.5" /> Merge fields (insert into {target})
                </p>
                <div className="flex flex-wrap gap-2">
                    {buttons.map((name) => (
                        <button
                            key={name}
                            type="button"
                            onClick={() => onInsert(name)}
                            className="px-2.5 py-1 text-xs font-mono rounded-md border border-indigo-200 bg-indigo-50 text-indigo-700 hover:bg-indigo-100"
                        >
                            {`{{${name}}}`}
                        </button>
                    ))}
                </div>
                <p className="text-xs text-gray-500">
                    You can also type your own, e.g. {"{{bookingDate}}"}. Every field used needs a value.
                </p>
            </div>

            {usedAuto.length > 0 && (
                <div className="flex flex-col gap-1 text-xs text-gray-600">
                    {usedAuto.map((f) => (
                        <p key={f}>
                            <span className="font-mono">{`{{${f}}}`}</span> is filled automatically:{" "}
                            <span className="font-semibold">{auto[f] || "(not set)"}</span>
                        </p>
                    ))}
                </div>
            )}

            {fields.length > 0 && (
                <div className="flex flex-col gap-2">
                    <p className="text-xs font-semibold text-gray-600">
                        {perRecipient ? "Value for everyone" : "Values"}
                    </p>
                    <div className="grid gap-2 sm:grid-cols-2">
                        {fields.map((f) => (
                            <label key={f} className="flex flex-col gap-1 text-xs text-gray-500">
                                <span className="font-mono">{f}</span>
                                <input
                                    value={values.all[f] ?? ""}
                                    onChange={(e) => setAll(f, e.target.value)}
                                    placeholder={perRecipient ? "Same for every recipient" : "Value"}
                                    className="input !py-1.5 bg-white"
                                />
                            </label>
                        ))}
                    </div>

                    {perRecipient && (
                        <>
                            <p className="text-xs font-semibold text-gray-600 mt-1">
                                Per recipient (optional, replaces the value for everyone)
                            </p>
                            <div className="overflow-x-auto">
                                <table className="w-full text-xs">
                                    <thead>
                                        <tr className="text-left text-gray-500">
                                            <th className="py-1 pr-2 font-semibold">Recipient</th>
                                            {fields.map((f) => (
                                                <th key={f} className="py-1 pr-2 font-mono font-semibold">{f}</th>
                                            ))}
                                        </tr>
                                    </thead>
                                    <tbody>
                                        {emails.map((email) => (
                                            <tr key={email}>
                                                <td className="py-1 pr-2 text-gray-700 break-all">{email}</td>
                                                {fields.map((f) => (
                                                    <td key={f} className="py-1 pr-2">
                                                        <input
                                                            value={values.byEmail[email.toLowerCase()]?.[f] ?? ""}
                                                            onChange={(e) => setOwn(email, f, e.target.value)}
                                                            placeholder={values.all[f] || ""}
                                                            className="input !py-1 !text-xs bg-white min-w-[8rem]"
                                                        />
                                                    </td>
                                                ))}
                                            </tr>
                                        ))}
                                    </tbody>
                                </table>
                            </div>
                        </>
                    )}
                    {emails.length > MAX_ROWS && (
                        <p className="text-xs text-gray-500">
                            Per-recipient values can be typed for up to {MAX_ROWS} recipients.
                        </p>
                    )}
                </div>
            )}
        </div>
    );
}
