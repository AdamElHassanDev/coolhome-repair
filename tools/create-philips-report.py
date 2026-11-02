#!/usr/bin/env python3
"""Generate the anonymized Philips engineering review from explicitly curated findings.
No account snapshots, credentials or application configuration are read by this generator.
Run: python3 tools/create-philips-report.py
"""
from pathlib import Path
from html import escape
import re
from reportlab.pdfgen.canvas import Canvas
from reportlab.platypus import SimpleDocTemplate, Paragraph, Spacer, Table, TableStyle, PageBreak, KeepTogether, Flowable
from reportlab.lib import colors
from reportlab.lib.styles import getSampleStyleSheet, ParagraphStyle
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.lib.enums import TA_LEFT
from reportlab.lib.pagesizes import A4
from pypdf import PdfReader

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'output/pdf/Philips-Coolhome-Technical-Report.pdf'
FONT = Path('/usr/share/fonts/liberation-sans-fonts')
for name, filename in [('Sans','LiberationSans-Regular.ttf'),('Sans-Bold','LiberationSans-Bold.ttf'),('Sans-Italic','LiberationSans-Italic.ttf')]:
    pdfmetrics.registerFont(TTFont(name, str(FONT/filename)))
pdfmetrics.registerFontFamily('Sans',normal='Sans',bold='Sans-Bold',italic='Sans-Italic',boldItalic='Sans-Bold')
pdfmetrics.registerFont(TTFont('Mono','/usr/share/fonts/liberation-mono-fonts/LiberationMono-Regular.ttf'))
INK=colors.HexColor('#172D2B'); TEAL=colors.HexColor('#21837C'); MUTED=colors.HexColor('#617570'); PALE=colors.HexColor('#EEF5F3'); LINE=colors.HexColor('#DDE7E4'); WHITE=colors.white
W,H=A4; LEFT=48; RIGHT=48; WIDTH=W-LEFT-RIGHT
styles={
 'kicker':ParagraphStyle('kicker',fontName='Sans-Bold',fontSize=9,leading=12,textColor=TEAL,spaceAfter=9),
 'title':ParagraphStyle('title',fontName='Sans-Bold',fontSize=29,leading=32,textColor=INK,spaceAfter=12),
 'h1':ParagraphStyle('h1',fontName='Sans-Bold',fontSize=23,leading=27,textColor=INK,spaceAfter=12),
 'h2':ParagraphStyle('h2',fontName='Sans-Bold',fontSize=12.2,leading=16,textColor=INK,spaceBefore=10,spaceAfter=5),
 'body':ParagraphStyle('body',fontName='Sans',fontSize=10.2,leading=14.2,textColor=INK,spaceAfter=8),
 'small':ParagraphStyle('small',fontName='Sans',fontSize=8.7,leading=11.7,textColor=MUTED,spaceAfter=5),
 'table':ParagraphStyle('table',fontName='Sans',fontSize=9.1,leading=12.3,textColor=INK),
 'tablehead':ParagraphStyle('tablehead',fontName='Sans-Bold',fontSize=9,leading=12,textColor=WHITE),
 'code':ParagraphStyle('code',fontName='Mono',fontSize=8.4,leading=11.8,textColor=INK,backColor=PALE,borderPadding=9,spaceBefore=4,spaceAfter=10),
 'callout':ParagraphStyle('callout',fontName='Sans-Bold',fontSize=11.3,leading=15.5,textColor=TEAL),
 'bullet':ParagraphStyle('bullet',fontName='Sans',fontSize=10.2,leading=14.2,textColor=INK,leftIndent=11,firstLineIndent=-11,spaceAfter=7),
}
S=[]
def p(text,style='body'):return Paragraph(text,styles[style])
def add(text,style='body'):S.append(p(text,style))
def h(text):add(text,'h2')
def bullet(text):add('- '+text,'bullet')
def table(headers,rows,widths=None,padding=8):
    data=[[p(escape(x),'tablehead') for x in headers]]+[[p(x,'table') for x in row] for row in rows]
    t=Table(data,colWidths=widths or [WIDTH/len(headers)]*len(headers),hAlign='LEFT',repeatRows=1)
    t.setStyle(TableStyle([('BACKGROUND',(0,0),(-1,0),TEAL),('VALIGN',(0,0),(-1,-1),'TOP'),('LEFTPADDING',(0,0),(-1,-1),10),('RIGHTPADDING',(0,0),(-1,-1),10),('TOPPADDING',(0,0),(-1,-1),padding),('BOTTOMPADDING',(0,0),(-1,-1),padding),('LINEBELOW',(0,0),(-1,0),.5,TEAL),('LINEBELOW',(0,1),(-1,-1),.4,LINE),('ROWBACKGROUNDS',(0,1),(-1,-1),[WHITE,colors.HexColor('#F7FAF9')])]))
    S.append(t);S.append(Spacer(1,8))
def callout(text):
    t=Table([[p(text,'callout')]],colWidths=[WIDTH]);t.setStyle(TableStyle([('BACKGROUND',(0,0),(-1,-1),PALE),('LINEBEFORE',(0,0),(0,0),3,TEAL),('LEFTPADDING',(0,0),(-1,-1),14),('RIGHTPADDING',(0,0),(-1,-1),14),('TOPPADDING',(0,0),(-1,-1),12),('BOTTOMPADDING',(0,0),(-1,-1),12)]));S.append(t);S.append(Spacer(1,10))
def page(number,title):
    if S:S.append(PageBreak())
    add(f'ENGINEERING REVIEW  /  {number:02d}','kicker');add(title,'h1')
def refs(text):add('Evidence: '+text,'small')

# 1
add('INDEPENDENT TECHNICAL REVIEW  /  02 NOVEMBER 2026','kicker')
add('Philips Coolhome<br/>Reliability &amp; Feature Continuity','title')
add('Prepared for Philips / Elboni application and IoT engineering. Android package <b>com.philipsch.androidpr</b>, V1.2.5 / 12871. Anonymized owner-authorized investigation; not an official Philips assessment.','body')
callout('The strongest findings are actionable client-side mechanisms, not a complete attribution of every reported fault to the app, cloud or firmware.')
h('Executive findings')
table(['Finding','Evidence and implication'],[
 ('Temperature validity gap','The downloaded product panel converts an optional room value without a finite/missing guard. A second helper maps missing values to zero. These paths can render NaN or fabricated zero. <b>Source verified.</b> [E2]'),
 ('Requested state can lead reported state','The target control updates local display before device feedback. Its inspected timeout reference is not assigned the command start time. Pending state needs a reliable deadline and separate presentation. <b>Source verified risk.</b> [E2]'),
 ('Removed tabs did not remove all services','Scenes/Statistics tab configuration is commented out in V1.2.5, while SDKs remain. Family-scoped access recovered two existing rules unchanged; a new manual scene passed configuration CRUD. <b>Source and live verified.</b> [E1,E5]'),
 ('Transport success is not AC confirmation','HTTP acceptance and SENDACK are distinct from MATTR/READRESP or reports. The authorized account produced correlated device reads over MQTT v2. <b>Protocol and live verified.</b> [E4,E5]'),
 ],[142,WIDTH-142])
h('Requested vendor response')
add('Prioritize finite-value decoding, evidence-aware state, correlated feedback and reliable pending-command deadlines. Restore account-scoped rule access with backups and readback checks. Publish model/firmware capability contracts before exposing power limits or advanced maintenance operations. Acceptance criteria and reproducible tests appear on pages 7-8.')
add('<b>Boundary:</b> the personal repair is independently implemented and separately signed. It is not a patch to the vendor binary, does not inherit its private storage, and does not bypass authentication, licensing, TLS or firmware protections. It has not been sent to Philips.','small')

# 2
page(2,'Scope, architecture & historical evidence')
add('The investigation combines public Android artifacts, a downloaded product-specific React Native panel, native SDK inspection and authorized account/device tests. Source-code patterns are separated from official-app runtime reproduction throughout this report.')
add('<b>Owner-reported faults:</b> incorrect online/offline indications, stale power/operating state, invalid or NaN temperatures, commands appearing successful without response, delayed updates and inaccessible automations. Concrete code mechanisms explain several risks; not every official-app incident was reproduced or assigned definitively to app, cloud or firmware.')
table(['Android artifact','What was established'],[
 ('V1.2.0 / 12816','Historical APK obtained. Its OEM configuration includes the Scene and Statistics tab definitions used as a comparison baseline.'),
 ('V1.2.4 / 12870','APK obtained as the preceding-release reference. No complete feature-by-feature behavioral equivalence or regression claim is made.'),
 ('V1.2.5 / 12871','Latest inspected artifact; the official Play installation on the test phone was verified at this version. Scene/Statistics tab entries are commented out, but related SDKs and screens remain.'),
 ],[128,WIDTH-128])
refs('[E1] APK manifests, artifact inventory and OEM configuration diff. Official release descriptions provide corroboration, not backend validation. [P1,P2]')
h('Established application stack')
bullet('<b>Android shell and Philips business modules:</b> device lists, account/family context, scenes, automation and native network services.')
bullet('<b>Quectel/Quec OEM platform:</b> authenticated HTTPS services, product thing models (TSL), cloud business-attribute storage and multiple channel implementations.')
bullet('<b>React Native product panel:</b> dynamically supplied control code. A shared SDK or broad product schema is not a guarantee that every feature exists on the connected firmware.')
bullet('<b>Feedback channels:</b> cloud/socket connectivity, device presence and property reports have distinct representations. Their existence allows a correct separation; it does not prove all official UI callers respect that separation.')
h('Account and hardware scope')
add('One authorized account-bound AC was exercised through an authorized Samsung SM-A057F running Android 15. Its physical marketing model was not identified. Additional real AC models, compressor operation and all optional controls were not validated. This report contains no customer credentials, account names, family IDs, device keys or rule names.')
add('<b>Implementation boundary:</b> a re-signed navigation-restoration experiment hit Google Play verification before login. No checks were removed. The functional repair is independently implemented, separately signed and preserves the official installation. [E1,E5]','small')

# 3
page(3,'Temperature faults: concrete code paths')
h('F1. Optional room value reaches Number() without validation')
add('In the actual downloaded panel, module <b>1269</b> reads the optional room-temperature attribute and directly formats its numeric conversion. If the property is absent, JavaScript numeric conversion yields NaN. A blank string becomes zero. The rendering path has no local finite/missing guard before appending the temperature unit. [E2]')
add('Number(undefined)  // NaN<br/>Number("")         // 0','code')
table(['Condition','Required display behavior'],[
 ('Absent, null, blank or malformed room value','Show unavailable, with reason/freshness context. Never substitute 0 or render NaN, undefined or null.'),
 ('Valid measured room value','Decode using the measurement property and explicit unit. Timestamp the accepted observation; do not use the target setting as room temperature.'),
 ('Old but syntactically valid measurement','Show explicitly last-known/stale data, or unavailable. A fresh HTTP fetch of a cloud shadow does not refresh the measurement itself.'),
 ],[160,WIDTH-160])
h('F2. The generic temperature helper fabricates a missing-value zero')
add('Module <b>934</b>, <b>parseTemperature</b>, returns zero when its input is considered missing, and otherwise converts without a general finite guard. This creates a second path by which absence can masquerade as a real measurement or setting. The report identifies a reproducible code condition; it does not claim that every owner-reported NaN incident was replayed inside the official UI. [E2]')
h('F3. Shared temperature bounds require a unit-specific profile')
add('The account product schema combines a 16-88 target range. Panel module <b>933</b> instead maps Celsius to <b>16-31 in 0.5 steps</b> and Fahrenheit to <b>61-88 in 1-degree steps</b>. Module 934 disables target adjustment in Auto/Fan or Eco. Treating the schema maximum as 88 degrees Celsius would be a serious adapter error. [E2,E7]')
callout('Vendor acceptance: every temperature must pass source, type, finite-value, unit, range, step and freshness validation before it can be displayed as current or submitted as a target.')
refs('[E2] product-panel/index.android.bundle: modules 1269, 933, 934. [E7] model-profile.md and deterministic model tests. The original helper sits in module 1269; module 1305 is a dependency, not the location of this rendering helper.')

# 4
page(4,'State, pending commands & connectivity')
h('F4. The target panel mixes local intent with the display')
add('Module <b>1373</b> updates its local target display immediately, before device feedback. An 800 ms debounce batches writes. A target-property event clears the local pending flag. The timeout reference starts at zero; in the inspected module it is not assigned the command start time, while a one-second interval compares it with wall time. This cannot reliably measure elapsed time for the current command. [E2]')
add('<b>Implication:</b> a responsive dial can show what the user requested while the AC is still unchanged. A pending flag released by a generic property event or callback cannot, by itself, establish that the latest requested value was applied. The exact official-runtime failure frequency was not measured.')
h('F5. Cache and channel callbacks need explicit evidence labels')
add('Native <b>IDevServiceImpl</b> contains cached TSL/business-attribute paths. Cached schema can be emitted immediately while the network update is saved for later callers. The MQTT channel also stores and replays a last online payload when subscribing. Both can be useful, provided they are labeled as cached rather than fresh device observations. [E3,E4]')
table(['Stage','Meaning','UI state'],[
 ('User selects a value','Local intent only','Pending request; confirmed value remains visible'),
 ('HTTP accepted / SENDACK','Transport or cloud accepted the request','Still pending; no property confirmation'),
 ('Matching fresh device property feedback','READRESP with a live read correlation, or an accepted fresh report','Reconcile reported value; confirm only if it matches current intent'),
 ('Timeout / disconnect / cancellation','Physical outcome may be unknown','Show not confirmed; refresh; never blindly replay the command'),
 ],[120,182,WIDTH-302])
h('F6. Phone network, cloud channel and AC presence are independent')
add('The authorized MQTT v2 path produced separate subscription, presence, acknowledgement and property messages. The old v1 WebSocket endpoint timed out <b>from this environment</b>; this is not proof of a universal vendor outage. Losing the phone network must not label the AC offline. Cached online events, retained MQTT messages and old reports must not revive current state. [E4,E5,P4]')
refs('The replacement is a working reference for these separations, not proof that all owner symptoms originated in one code path. No global hardware sequence number was established; adapters must not invent causal ordering from arrival order alone.')

# 5
page(5,'Feature continuity & advanced capability limits')
h('F7. Scenes and Statistics were hidden at navigation level')
add('The historical-to-latest OEM configuration diff comments out <b>smart_scene</b> and <b>smart_analyze</b>. Scene/automation activities, repositories and models remain compiled. Authenticated <b>family-scoped</b> APIs recovered two enabled rules and their full details. Unscoped queries returned explicit family-context errors; these were not evidence of a removed backend. [E1,E5]')
add('A new, unreferenced manual scene passed create, identity readback, rename/readback, delete and absence verification. It was never executed. This validates that configuration path for the tested account, not all automation mutations or legacy scheduling interfaces. Existing rules were left unchanged. [E5]')
table(['Capability','Evidence and current limit'],[
 ('Gear / compressor power limits','No gear/power-limit property was found in the actual account TSL or product panel. Hardware support remains unknown. Philips advertises Gear Control for a different named Ab1 model; that does not establish support here. [P3]'),
 ('Watts, compressor frequency, humidity, outdoor temperature','No genuine measurement for these was established. A display-mode or fault flag is not sensor telemetry. Rated input power must not be shown as live consumption.'),
 ('Energy / runtime','Shared schema contains kWh/runtime candidates with old/default values. No functioning meter was verified; zero was not promoted into measured statistics.'),
 ('Modes, fan, swing, Eco, Quiet, Turbo, Sleep, display','The actual panel/interface and reports expose standard fields. Only bounded target changes were physically exercised. Current values are not proof that every optional setting works.'),
 ('Maintenance / inspection / sterilization','Generic writable flags are insufficient. These remain blocked unless separately verified and explicitly authorized; no firmware or safety controls were changed.'),
 ('Timers and sleep profiles','Supplemental read-only discovery returned zero v2 timers and zero sleep-curve profiles for this AC. Dedicated editors and exhaustive legacy timer recovery are not claimed.'),
 ],[148,WIDTH-148])
callout('Eco is not Gear Control. The inspected Eco path is a composite settings operation, including a 27-degree target and Auto fan. It must not be presented as an equivalent compressor power cap. [E2]')
refs('Physical marketing model, accepted gear values and a legitimate product-specific gear interface are still required. Cross-OEM similarities are discovery leads, not compatibility evidence.')

# 6
page(6,'Validation: observed behavior versus remaining gaps')
add('The following evidence concerns the independently implemented controller and authorized account. It does not demonstrate that the official application was patched. Functional runs were recorded on the v0.3.0 controller lineage before the current visual restyle. [E5]')
table(['Check','Recorded result and boundary'],[
 ('Fresh device feedback','MQTT v2 CONNECT/SUBSCRIBE succeeded. A read produced SENDACK, then matching MATTR/READRESP with typed values. Room reports continued around 22-22.5 degrees Celsius.'),
 ('Reversible target test','19 to 19.5 to 19 degrees Celsius was observed through the installed controller and confirmed by device feedback. Power remained off. This does not validate compressor output.'),
 ('Rapid target commands','Three rapid plus taps requested and confirmed 20.5 from 19; three minus taps restored and confirmed 19. Intermediate feedback did not redefine the latest relative target intent. Power remained off.'),
 ('Phone connectivity loss','Only the test phone Wi-Fi was disabled, then restored in cleanup. Controls became unavailable without asserting AC offline. Reconnect produced fresh feedback. Actual AC mains/module failure was not exercised.'),
 ('Freshness / restart','A 100-second foreground observation retained unchanged target state while partial room reports arrived. Encrypted session continuity survived reinstall/restart; the password was not persisted.'),
 ('Rule and scene safety','Two existing automation configurations were backed up and compared unchanged. Temporary manual-scene CRUD succeeded and cleanup was verified. No existing rule or scene was executed.'),
 ],[131,WIDTH-131])
h('Automated regression evidence')
add('<b>33 state-reducer tests plus 5 target-intent scenarios</b>; <b>15 model-adapter tests</b>; <b>109 offline automation/scene assertions</b>; <b>60 Android instrumentation methods</b> in the default run (59 synthetic; one guarded live method does no work by default). Separately enabled read-only live UI checks passed. Build/lint recorded zero errors, and the source archive was rebuilt from a fresh extraction. [E5]')
h('What has not been demonstrated')
add('Power cycles; every mode/fan/airflow/Eco/Quiet/Sleep/display change; multiple physical ACs; physical AC offline/recovery; long-term firmware behavior; Fahrenheit edits; token renewal; local/background automations; a complete visual multi-condition builder; or every legacy timer type. Automation mutation endpoints and manual scene execution were mock-tested only. No firmware, maintenance, inspection or raw undocumented hardware command was sent.')
refs('Configuration validation: cloud CRUD and readback. Hardware validation: bounded target feedback only. Neither is a claim of exhaustive AC functionality or backend reliability.')

# 7
page(7,'Prioritized vendor remediation & acceptance criteria')
table(['Priority / owner','Concrete change','Release acceptance'],[
 ('P0 - panel / model adapter','Centralize temperature and property decoding. Keep room/target separate. Validate missing, finite, unit, range and step before render/write.','No NaN/undefined/fabricated zero; 88 is never treated as a Celsius target. Missing/invalid/stale reasons are visible.'),
 ('P0 - state / transport','Introduce a single reported-state authority and separate cache, desired intent and pending command records. Exclude HTTP/SENDACK from property confirmation.','Displayed confirmed values change only after valid feedback. Wrong-device, retained, duplicate, stale and old-session messages cannot confirm a command.'),
 ('P0 - command UX','Use per-command monotonic deadlines, correlation and latest-intent handling. Serialize/coalesce rapid writes; disable offline queuing and blind write retries.','Dropped feedback times out honestly. Rapid relative taps honor the latest intent despite intermediate reports. Reconnect reads before another write.'),
 ('P1 - connectivity / lifecycle','Track phone network, cloud subscription, device presence and property freshness separately. Own one subscription and bounded polling fallback.','Phone network loss shows cloud unavailable, not AC offline. Resume/reconnect refreshes once; no duplicate subscriptions or unbounded polling.'),
 ('P1 - automation / product','Restore family-aware list/detail/edit/status/delete access. Back up all pages/details; check stale edits and read back changes.','Existing hidden rules remain recoverable. No destructive change without a concrete confirmation and durable backup. Partial backups never report complete.'),
 ('P2 - firmware / platform / product','Publish model/firmware capability contracts, units, exclusions and gear semantics. Keep experimental/maintenance actions separate.','Unsupported fields stay hidden or read-only. Gear, watts and compressor telemetry require verified definitions and real reports, not shared-schema flags.'),
 ],[100,198,WIDTH-298])
h('Instrumentation needed to close the remaining diagnosis')
add('Add privacy-safe structured tracing across intent ID, HTTP request/ticket, broker message/read ID, device event time, retained/duplicate flags and accepted property evidence. Record refusal reasons without logging passwords, tokens or customer identifiers. Correlate official-app incidents with device/firmware traces before assigning a definitive app-versus-cloud-versus-firmware root cause.')
callout('Do not ship only a refreshed online badge. A reliable controller must make the origin, age and confirmation status of every actionable value explicit.')

# 8
page(8,'Reproduction plan & evidence index')
add('Run first against a deterministic transport fixture; repeat on a consenting device only with original settings recorded and restored. These are proposed vendor acceptance tests, not claims that all cases were reproduced in the official app.','small')
table(['Injection / sequence','Expected result'],[
 ('Omit room property; then supply blank, NaN-like text and infinity','Unavailable with a reason; no NaN or fabricated zero. A valid later report recovers normally.'),
 ('Accept write / SENDACK but drop all property feedback','Confirmed value stays unchanged; pending expires as not confirmed. No automatic hardware retry.'),
 ('Send A then B; deliver older A after newer B / after reconnect','B remains latest intent; older or prior-session evidence cannot overwrite or confirm it.'),
 ('Disconnect phone; replay retained online; restore network','Cloud unavailable is separate from AC presence. Retained online is not freshness; reconnect issues a bounded real read.'),
 ('Emit only partial room reports for over 100 seconds','Unchanged target/power receive independent bounded refresh; room traffic cannot hide stale control fields.'),
 ('Enable family context; paginate rules; alter one between reads','Every family/page/detail is preserved. Inconsistent or partial backup blocks mutation; existing rules remain unchanged.'),
 ('Advertise maintenance/gear in a broad schema without a verified profile','No experimental write control becomes active. Unit/range/feature gates remain mandatory.'),
 ],[207,WIDTH-207],padding=6)
h('Local evidence index')
add('<b>E1 - Artifact/history:</b> <font name="Mono">docs/research-artifacts.json</font>; V1.2.0/1.2.4/1.2.5 manifests; <font name="Mono">assets/config/enboli_app_config.yml</font> tab diff. Earlier exploratory notes in apk-analysis.md are superseded by its final integration status.','small')
add('<b>E2 - Actual product panel:</b> <font name="Mono">research/product-panel/index.android.bundle</font>, modules 1269, 933, 934, 1373, 804 and 1330. SHA-256:<br/><font name="Mono">14aeb954355abd079f91fd2a183004c29e2629a2b6d298f1c14a84faff25ee3f</font>. Dynamic panel identity matters independently of APK version.','small')
add('<b>E3 - Native cache/state paths:</b> IDevServiceImpl.queryProductTSLWithCache / queryBusinessAttributesWithCache; app/device/iot/IotChannelController.writeDpsByHttp. <b>E4 - Native/protocol evidence:</b> sdk/mqtt/channel/QuecMqttChannelManager, QuecMqttSubscribeManager; QuecWsChannelManager; <font name="Mono">docs/protocol-feedback.md</font>.','small')
add('<b>E5 - Authoritative validation record:</b> <font name="Mono">docs/RESULTS.md</font>, <font name="Mono">docs/validation.md</font>, <font name="Mono">deliverables/hardware-verification.json</font> and test-result files. Private traces exist for audit but are not embedded or distributed here. <b>E6 - Reference state design:</b> StateStore, SyncPolicy, TargetTemperatureIntent; state-architecture.md. <b>E7 - Capability/automation design:</b> model-profile.md, automation-architecture.md; exact TSL and SDK model validation.','small')
h('Public references')
for label,title,url in [
 ('P1','Google Play - Philips Coolhome','https://play.google.com/store/apps/details?id=com.philipsch.androidpr'),
 ('P2','Official iOS version history - independent corroboration of removed tabs','https://apps.apple.com/ro/app/philips-coolhome/id6743380203'),
 ('P3','Philips Ab1 specification - Gear Control on a different named model','https://www.philips.com.lb/en/c-p/FAC24VEAB1CBA1H_40/ab1-wall-mounted-ac-hanging-air-conditioner'),
 ('P4','OASIS MQTT 3.1.1 specification - transport and retained-message semantics','https://docs.oasis-open.org/mqtt/mqtt/v3.1.1/os/mqtt-v3.1.1-os.html')]:
    add(f'<b>{label}</b> - <link href="{escape(url,quote=True)}" color="#21837C"><u>{escape(title)}</u></link>','small')

class ReportCanvas(Canvas):
    def __init__(self,*args,**kwargs):
        super().__init__(*args,**kwargs)
        self.setTitle('Philips Coolhome - Engineering Reliability Review')
        self.setAuthor('Independent owner-authorized technical investigation')
        self.setSubject('Anonymized source findings, validation evidence and prioritized vendor remediations')
    def showPage(self):
        super().showPage()

def chrome(canvas,doc):
    canvas.saveState()
    if doc.page>1:
        canvas.setFont('Sans-Bold',8);canvas.setFillColor(TEAL);canvas.drawString(LEFT,H-29,'PHILIPS COOLHOME / ENGINEERING REVIEW')
        canvas.setStrokeColor(LINE);canvas.setLineWidth(.5);canvas.line(LEFT,H-37,W-RIGHT,H-37)
    canvas.setStrokeColor(LINE);canvas.line(LEFT,42,W-RIGHT,42)
    canvas.setFillColor(MUTED);canvas.setFont('Sans',7.7);canvas.drawString(LEFT,28,'Independent assessment | Anonymized | 02 Nov 2026')
    canvas.setFont('Sans-Bold',8);canvas.drawRightString(W-RIGHT,28,f'{doc.page:02d} / 08')
    canvas.restoreState()

OUT.parent.mkdir(parents=True,exist_ok=True)
doc=SimpleDocTemplate(str(OUT),pagesize=A4,rightMargin=RIGHT,leftMargin=LEFT,topMargin=54,bottomMargin=57,title='Philips Coolhome - Engineering Reliability Review',author='Independent owner-authorized technical investigation',allowSplitting=0)
doc.build(S,onFirstPage=chrome,onLaterPages=chrome,canvasmaker=ReportCanvas)
reader=PdfReader(str(OUT))
if len(reader.pages)!=8:raise RuntimeError(f'Expected 8 pages; got {len(reader.pages)}. Rebalance content before delivery.')
text='\n'.join(page.extract_text() or '' for page in reader.pages)
for pattern in [r'@', r'\b[0-9A-F]{12}\b', r'\bE[0-9]{4,}\b', r'\b[0-9]{15,17}\b']:
    if re.search(pattern,text):raise RuntimeError('Privacy-pattern check failed')
for token in ['NaN','1373','SENDACK','19.5','20.5','scene','Gear','109']:
    if token not in text:raise RuntimeError('Expected technical content missing: '+token)
(ROOT/'tmp/pdfs/philips-report-extracted.txt').write_text(text)
print(f'Created {OUT} ({len(reader.pages)} pages)')
