import { useEffect, useState } from "react";
import { useParams, useSearchParams, Link } from "react-router-dom";
import * as clubService from "../api/organizationService";
import { listAllProducts } from "../api/productService";
import { getClubModules, listTemplateTypes } from "../api/moduleService";
import {
    listChannelTemplates,
    createChannelTemplate,
    updateChannelTemplate,
    deleteChannelTemplate,
    contentsWithout,
} from "../api/templateService";
import ConfirmDialog from "../components/ConfirmDialog";
import {
    ArrowLeft,
    CheckCircle2,
    Globe,
    Home,
    Loader2,
    MessageSquare,
    Pencil,
    Plus,
    Trash2,
    AlertTriangle,
} from "lucide-react";

const SMS_MAX = 1600;
const GSM_EXTRA = "£¥èéùìòÇØøÅå€ÆæßÉÄÖÑÜ§¿äöñüà";

function errorText(err, fallback) {
    return err.response?.data?.errorMessage ?? err.message ?? fallback;
}

/** Segments as the carrier counts them: 160 / 153 per part, or 70 / 67 with special characters. */
function segmentInfo(text) {
    const unicode = [...text].some((ch) => ch.charCodeAt(0) > 127 && !GSM_EXTRA.includes(ch));
    const single = unicode ? 70 : 160;
    const multi = unicode ? 67 : 153;
    const segments = text.length === 0 ? 0 : text.length <= single ? 1 : Math.ceil(text.length / multi);
    return { unicode, segments };
}

const smsOf = (template) => template.contents.find((c) => c.channel === "SMS");

/**
 * SMS templates for one club + product (clubs on schema layout 9). A template can hold an email
 * and an SMS version side by side; this page manages the SMS version and leaves the email one as
 * it is. Tabs: one per enabled module, plus Global for the club's templates outside any module.
 */
export default function SmsTemplatesPage() {
    const { clubId, productId } = useParams();
    const [searchParams, setSearchParams] = useSearchParams();

    const [club, setClub] = useState(null);
    const [product, setProduct] = useState(null);
    const [modules, setModules] = useState([]);
    const [templates, setTemplates] = useState([]);
    const [types, setTypes] = useState([]);
    const [loading, setLoading] = useState(true);
    // The view the loaded templates belong to; while it differs from the current view, the list is loading.
    const [loadedKey, setLoadedKey] = useState(null);
    const [error, setError] = useState(null);
    const [message, setMessage] = useState(null);
    const [editor, setEditor] = useState(null);
    const [saving, setSaving] = useState(false);
    const [pendingRemove, setPendingRemove] = useState(null);
    const [reloadCount, setReloadCount] = useState(0);

    const isGlobal = searchParams.get("scope") === "global" || (!loading && modules.length === 0);
    const activeCode = isGlobal ? null : (searchParams.get("module")?.toUpperCase() ?? modules[0]?.code ?? null);
    const viewKey = `${isGlobal ? "global" : activeCode}|${reloadCount}`;
    const loadingList = !loading && loadedKey !== viewKey;

    useEffect(() => {
        let cancelled = false;
        Promise.all([
            clubService.getOrganization(clubId),
            listAllProducts().catch(() => []),
            getClubModules(clubId, productId).catch(() => ({ modules: [] })),
        ])
            .then(([clubData, allProducts, modulesData]) => {
                if (cancelled) return;
                setClub(clubData);
                setProduct(allProducts.find((p) => p.id === productId) ?? null);
                setModules((modulesData.modules ?? []).filter((m) => m.enabled));
            })
            .catch((err) => !cancelled && setError(errorText(err, "Failed to load club")))
            .finally(() => !cancelled && setLoading(false));
        return () => {
            cancelled = true;
        };
    }, [clubId, productId]);

    useEffect(() => {
        if (loading) return undefined;
        let cancelled = false;
        Promise.all([
            listChannelTemplates(clubId, productId, isGlobal ? { global: true } : { module: activeCode, global: false }),
            activeCode ? listTemplateTypes(productId, activeCode).catch(() => []) : Promise.resolve([]),
        ])
            .then(([list, typeList]) => {
                if (cancelled) return;
                setTemplates(list);
                setTypes(typeList);
            })
            .catch((err) => {
                if (cancelled) return;
                setTemplates([]);
                setError(errorText(err, "Failed to load templates"));
            })
            .finally(() => !cancelled && setLoadedKey(viewKey));
        return () => {
            cancelled = true;
        };
    }, [loading, isGlobal, activeCode, clubId, productId, viewKey]);

    function selectView(params) {
        setEditor(null);
        setError(null);
        setMessage(null);
        setSearchParams(params);
    }

    /** Merge fields offered in the editor: the template type's, else every one the module knows. */
    function variablesFor(templateKey) {
        const type = types.find((t) => t.key === templateKey);
        const names = type
            ? type.variables.map((v) => v.name)
            : [...new Set(types.flatMap((t) => t.variables.map((v) => v.name)))];
        return [...new Set([...names, "clubName", "productName"])];
    }

    function openEditor(state) {
        setError(null);
        setMessage(null);
        setEditor(state);
    }

    async function handleSave(e) {
        e.preventDefault();
        setSaving(true);
        setError(null);
        try {
            const sms = { channel: "SMS", body: editor.body };
            if (editor.template) {
                await updateChannelTemplate(clubId, productId, editor.template.id, {
                    name: editor.name,
                    contents: [...contentsWithout(editor.template, "SMS"), sms],
                }, activeCode ?? undefined);
                setMessage(`SMS for "${editor.name}" saved`);
            } else {
                await createChannelTemplate({
                    clubId,
                    productId,
                    global: isGlobal || undefined,
                    moduleCode: isGlobal ? undefined : activeCode,
                    templateKey: editor.templateKey ?? undefined,
                    name: editor.name,
                    contents: [sms],
                });
                setMessage(`SMS template "${editor.name}" created`);
            }
            setEditor(null);
            setReloadCount((n) => n + 1);
        } catch (err) {
            setError(errorText(err, "Failed to save template"));
        } finally {
            setSaving(false);
        }
    }

    /** Removes the SMS version; a template with no other channel is deleted. */
    async function handleRemove() {
        const template = pendingRemove;
        setPendingRemove(null);
        setError(null);
        try {
            const others = contentsWithout(template, "SMS");
            if (others.length === 0) {
                await deleteChannelTemplate(clubId, productId, template.id, activeCode ?? undefined);
            } else {
                await updateChannelTemplate(clubId, productId, template.id, { name: template.name, contents: others },
                    activeCode ?? undefined);
            }
            setMessage(`SMS removed from "${template.name}"`);
            setReloadCount((n) => n + 1);
        } catch (err) {
            setError(errorText(err, "Failed to remove SMS"));
        }
    }

    const typesWithoutTemplate = types.filter((t) => !templates.some((tpl) => tpl.templateKey === t.key));
    const { unicode, segments } = segmentInfo(editor?.body ?? "");

    return (
        <div className="min-h-screen bg-gray-50">
            <header className="flex items-center justify-between px-8 py-4 bg-white border-b border-gray-200 shadow-sm">
                <div className="flex items-center gap-3">
                    <Link to="/dashboard" className="text-gray-500 hover:text-gray-800" title="Home">
                        <Home className="w-5 h-5" />
                    </Link>
                    <Link to={`/clubs/${clubId}/providers`} className="text-gray-500 hover:text-gray-800">
                        <ArrowLeft className="w-5 h-5" />
                    </Link>
                    <h1 className="text-lg font-bold text-gray-800">
                        {club && product ? `SMS Templates — ${club.name} / ${product.name}` : "SMS Templates"}
                    </h1>
                </div>
                <Link
                    to={`/clubs/${clubId}/products/${productId}/test-sms`}
                    className="flex items-center gap-1.5 px-4 py-2 bg-white border border-gray-200 rounded-lg text-sm font-semibold text-gray-700 hover:bg-gray-50"
                >
                    <MessageSquare className="w-4 h-4" /> Test Send SMS
                </Link>
            </header>

            <main className="max-w-4xl mx-auto px-6 py-8 flex flex-col gap-5">
                {loading ? (
                    <div className="flex items-center gap-2 text-sm text-gray-500">
                        <Loader2 className="w-4 h-4 animate-spin" /> Loading...
                    </div>
                ) : (
                    <>
                        <div className="flex flex-wrap gap-2 border-b border-gray-200">
                            {modules.map((m) => (
                                <TabButton key={m.code} active={!isGlobal && activeCode === m.code}
                                    onClick={() => selectView({ module: m.code })}>
                                    {m.name}
                                </TabButton>
                            ))}
                            <TabButton active={isGlobal} onClick={() => selectView({ scope: "global" })}>
                                <Globe className="w-3.5 h-3.5" /> Global
                            </TabButton>
                        </div>

                        {message && (
                            <div className="flex items-center gap-2 px-4 py-3 bg-emerald-50 text-emerald-600 rounded-xl text-sm">
                                <CheckCircle2 className="w-4 h-4" /> {message}
                            </div>
                        )}
                        {error && (
                            <div className="flex items-center gap-2 px-4 py-3 bg-red-50 text-red-600 rounded-xl text-sm">
                                <AlertTriangle className="w-4 h-4 shrink-0" /> {error}
                            </div>
                        )}

                        {editor && (
                            <form onSubmit={handleSave}
                                className="bg-white border border-indigo-200 rounded-2xl p-6 shadow-sm flex flex-col gap-4">
                                <h2 className="text-base font-bold text-gray-800">{editor.title}</h2>
                                <div className="flex flex-col gap-1.5">
                                    <label htmlFor="sms-name" className="text-sm font-semibold text-gray-700">Name</label>
                                    <input id="sms-name" className="input" required maxLength={255} value={editor.name}
                                        disabled={Boolean(editor.template)}
                                        onChange={(e) => setEditor({ ...editor, name: e.target.value })} />
                                </div>
                                <div className="flex flex-col gap-1.5">
                                    <label htmlFor="sms-body" className="text-sm font-semibold text-gray-700">SMS text</label>
                                    <textarea id="sms-body" className="input text-sm" rows={5} required maxLength={SMS_MAX}
                                        value={editor.body} placeholder="Hi {{memberName}}, ..."
                                        onChange={(e) => setEditor({ ...editor, body: e.target.value })} />
                                    <p className="text-xs text-gray-500">
                                        {editor.body.length} / {SMS_MAX} characters · {segments} segment{segments === 1 ? "" : "s"}
                                        {unicode && " (special characters: 70 per segment)"}
                                    </p>
                                </div>
                                <div className="flex flex-wrap items-center gap-1.5">
                                    <span className="text-xs text-gray-500">Insert:</span>
                                    {editor.variables.map((v) => (
                                        <button type="button" key={v}
                                            className="px-2 py-0.5 rounded-full bg-indigo-50 text-indigo-700 text-xs font-mono hover:bg-indigo-100"
                                            onClick={() => setEditor({ ...editor, body: `${editor.body}{{${v}}}` })}>
                                            {`{{${v}}}`}
                                        </button>
                                    ))}
                                </div>
                                <div className="flex gap-2">
                                    <button type="submit" disabled={saving} className="btn-primary">
                                        {saving && <Loader2 className="w-4 h-4 animate-spin" />} Save SMS
                                    </button>
                                    <button type="button" className="px-4 py-2 text-sm font-semibold text-gray-600 hover:text-gray-900"
                                        onClick={() => setEditor(null)}>
                                        Cancel
                                    </button>
                                </div>
                            </form>
                        )}

                        <section className="bg-white border border-gray-200 rounded-2xl p-6 shadow-sm flex flex-col gap-4">
                            <div className="flex items-center justify-between gap-3">
                                <p className="text-sm text-gray-500">
                                    {isGlobal
                                        ? "The club's own SMS messages outside any module, available in all of its products."
                                        : "The module's templates. Add an SMS version next to the email one, or create an SMS-only template."}
                                </p>
                                <button type="button" className="btn-primary shrink-0"
                                    onClick={() => openEditor({
                                        title: "New SMS template", name: "", body: "", templateKey: null,
                                        variables: variablesFor(null),
                                    })}>
                                    <Plus className="w-4 h-4" /> New SMS template
                                </button>
                            </div>

                            {loadingList ? (
                                <div className="flex items-center gap-2 text-sm text-gray-500">
                                    <Loader2 className="w-4 h-4 animate-spin" /> Loading templates...
                                </div>
                            ) : templates.length === 0 && typesWithoutTemplate.length === 0 ? (
                                <p className="text-sm text-gray-500">No templates yet.</p>
                            ) : (
                                <ul className="flex flex-col divide-y divide-gray-100">
                                    {templates.map((t) => {
                                        const sms = smsOf(t);
                                        return (
                                            <li key={t.id} className="py-3 flex items-start justify-between gap-4">
                                                <div className="min-w-0 flex flex-col gap-1">
                                                    <div className="flex items-center gap-2 flex-wrap">
                                                        <span className="font-semibold text-gray-800">{t.name}</span>
                                                        {t.templateKey && <span className="text-xs font-mono text-gray-400">{t.templateKey}</span>}
                                                        {t.contents.map((c) => (
                                                            <span key={c.channel} className={`px-2 py-0.5 rounded-full text-[11px] font-semibold ${c.channel === "SMS" ? "bg-emerald-50 text-emerald-700" : "bg-gray-100 text-gray-600"}`}>
                                                                {c.channel}
                                                            </span>
                                                        ))}
                                                    </div>
                                                    <p className="text-sm text-gray-600 break-words">
                                                        {sms ? sms.body : <span className="italic text-gray-400">No SMS version yet</span>}
                                                    </p>
                                                </div>
                                                <div className="flex gap-1 shrink-0">
                                                    <button type="button" title={sms ? "Edit SMS" : "Add SMS"}
                                                        className="p-2 rounded-lg text-gray-500 hover:bg-gray-100 hover:text-gray-800"
                                                        onClick={() => openEditor({
                                                            title: `${sms ? "Edit" : "Add"} SMS for "${t.name}"`, template: t,
                                                            name: t.name, body: sms?.body ?? "", variables: variablesFor(t.templateKey),
                                                        })}>
                                                        {sms ? <Pencil className="w-4 h-4" /> : <Plus className="w-4 h-4" />}
                                                    </button>
                                                    {sms && (
                                                        <button type="button" title="Remove SMS"
                                                            className="p-2 rounded-lg text-gray-500 hover:bg-red-50 hover:text-red-600"
                                                            onClick={() => setPendingRemove(t)}>
                                                            <Trash2 className="w-4 h-4" />
                                                        </button>
                                                    )}
                                                </div>
                                            </li>
                                        );
                                    })}
                                    {typesWithoutTemplate.map((type) => (
                                        <li key={type.key} className="py-3 flex items-start justify-between gap-4">
                                            <div className="flex flex-col gap-1">
                                                <div className="flex items-center gap-2">
                                                    <span className="font-semibold text-gray-500">{type.name}</span>
                                                    <span className="text-xs font-mono text-gray-400">{type.key}</span>
                                                </div>
                                                <p className="text-sm italic text-gray-400">{type.description}</p>
                                            </div>
                                            <button type="button" title="Create SMS"
                                                className="p-2 rounded-lg text-gray-500 hover:bg-gray-100 hover:text-gray-800"
                                                onClick={() => openEditor({
                                                    title: `Create SMS for "${type.name}"`, name: type.name, body: "",
                                                    templateKey: type.key, variables: variablesFor(type.key),
                                                })}>
                                                <Plus className="w-4 h-4" />
                                            </button>
                                        </li>
                                    ))}
                                </ul>
                            )}
                        </section>
                    </>
                )}
            </main>

            <ConfirmDialog
                open={Boolean(pendingRemove)}
                title="Remove SMS version"
                message={pendingRemove && contentsWithout(pendingRemove, "SMS").length > 0
                    ? `The SMS version of "${pendingRemove.name}" will be removed. Its email version stays.`
                    : `"${pendingRemove?.name}" has no other version, so the template will be deleted.`}
                confirmLabel="Remove"
                danger
                onConfirm={handleRemove}
                onCancel={() => setPendingRemove(null)}
            />
        </div>
    );
}

function TabButton({ active, onClick, children }) {
    return (
        <button type="button" onClick={onClick}
            className={`flex items-center gap-1.5 px-4 py-2 -mb-px border-b-2 text-sm font-semibold ${active ? "border-indigo-600 text-indigo-700" : "border-transparent text-gray-500 hover:text-gray-800"}`}>
            {children}
        </button>
    );
}
