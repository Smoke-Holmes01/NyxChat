"""Print the AndroidJUnitRunner class argument or check an existing -w -r log.

The Android test sources in this project use one @Test fun per case.
Compare method names as well as totals so that an old test APK, skipped case
or repeated result cannot silently take the place of a new test.
"""
import argparse
from collections import Counter
from pathlib import Path
import re

PACKAGE = "io.nyxchat.android."
SOURCE = Path(__file__).resolve().parents[1] / "app/src/androidTest/java/io/nyxchat/android"
CORE = """
EngineTest LocalToolsScreenTest ChatGptTest VertexIntegrationTest
McpAccountsTest ProviderTest McpScreenTest WorkTransferTest
DrawingScreenTest ModelSettingsTest MemoryScreenTest HistoryScreenTest
KeyboardTest StartupTest DraftImportTest AttachmentScreenTest
FlowTest PictureTest MigrationTest BackupTest
HistoryUpdatesTest StorageTest StorageScreenTest SummaryScreenTest
MessageActionsTest ExportScreenTest ReadingScreenTest SearchScaleTest
""".split()
EXTRA = """
AppearanceScreenTest AssistantScreenTest ExtensionScreenTest MemoryEditorTest
NetworkScreenTest PhoneScreenTest ProviderScreenTest ReaderTest
RuleTest SourceScreenTest StatsScreenTest ThinkingScreenTest
WebScreenTest WorkScreenTest#createBindChangeFolderEditAndDelete
""".split()
NARROW = """
ExportScreenTest#keywordSelectionReadsOldAttachmentsAndNeverExportsHiddenRows
LocalToolsScreenTest DrawingScreenTest MessageActionsTest HistoryScreenTest
""".split()
STORAGE = ["BackupDialogTest", "StorageScreenTest"]
LOCAL_DATA = ["SummaryScreenTest", *STORAGE, "BackupTest"]
SUITES = {
    "core": CORE,
    "upgrade": ["UpgradeFixtureTest"],
    "trial": ["TrialTest"],
    "terminal-restart": ["TerminalScreenTest#reconnectAfterCompanionStopsDoesNotReplayInput"],
    "terminal-away": ["TerminalScreenTest#backgroundJobFinishesWhileAway"],
    "terminal-deadline": ["TerminalScreenTest#onlyModelJobStopsAtFifteenMinutes"],
    "work-renew": ["WorkScreenTest#renewPickerGrantWithOpenDraft"],
    "work-mount": ["WorkScreenTest#mountPickerFixture"],
    "work-denied": ["WorkScreenTest#missingGrantAndSymbolicLinkCannotExposeFiles"],
    "linux": ["LinuxTest"],
    "memory": ["MemoryScreenTest"],
    "thinking": ["ThinkingScreenTest"],
    "phone": [
        "PhoneScreenTest",
        "EngineTest#deviceApprovalIsBoundToOneTurnAndLeaksNoUiIntoTrace",
        "EngineTest#reconnectRejectsStaleChoiceWithoutRevokingNewGrant",
        "EngineTest#deviceRefusalStopAndRevocationAreFinal",
        "EngineTest#approvedWindowImageIsOnlyInToolFollowup",
    ],
    "lifecycle": ["LifecycleTest"],
    "lifecycle-35": [
        "LifecycleTest#rotateThenHideStopsPartialReply",
        "LifecycleTest#keepRunningAndCancelFromNotification",
        "LifecycleTest#rapidRepliesRetireForegroundServiceAfterStart",
        "LifecycleTest#emulatorScreenOffStopsAll",
    ],
    "overlay": ["OverlayTest"],
    "qr-camera": ["QrCameraTest"],
    "qr-picker": ["QrPickerTest"],
    "public-mcp": ["PublicMcpTest"],
    "public-github": ["GithubImportTest"],
    # Only on an isolated API 35 test AVD with the matching opt-in arguments.
    "fixture-backup": ["BackupScreenFixtureTest"],
    "fixture-phone": ["PhoneServiceTest#isolatedFixtureWindow"],
    "fixture-reconnect": ["PhoneServiceTest#reconnectRequiresFreshGrant"],
    "fixture-denied": ["DeviceToolFixtureTest#missingUsageAccessDoesNotReturnAnyAppNames"],
    "fixture-calendar": ["DeviceToolFixtureTest#emptyCalendarAndUsageReportRequireSeparateApprovals"],
    "fixture-clipboard": ["DeviceToolFixtureTest#clipboardRoundTripSendsOnlyReviewedTextAndRejectSharesNothing"],
    "terminal-ui": [
        "TerminalScreenTest#draftsAndSelectedTabSurviveNavigationAndRotation",
        "TerminalScreenTest#closedTabDoesNotPassADraftToItsReplacement",
        "TerminalScreenTest#tallJobShowsLastLineAndExit",
        "TerminalScreenTest#openSwitchExecuteAndClose",
    ],
    "extra": EXTRA,
    "extra-no-webview": [target for target in EXTRA if target != "ReaderTest"],
    "narrow": NARROW,
    "storage-narrow": STORAGE,
    "data-pdf": LOCAL_DATA + [
        "DocumentImportTest#readsTextPdfInPageOrderWithBothRenderers",
        "DocumentImportTest#blankAndOversizePdfsLeaveNoTemporaryCopy",
    ],
    "data-no-pdf": LOCAL_DATA + ["DocumentImportTest#unsupportedRendererReportsRequirementAndDiscardsTemporaryFile"],
}


def package_for(name):
    return "io.nyxchat.terminal." if name == "LinuxTest" else PACKAGE


def expected_cases(targets):
    cases = set()
    for target in targets:
        name, _, method = target.partition("#")
        package = package_for(name)
        source = SOURCE if package == PACKAGE else (
            Path(__file__).resolve().parents[1] / "terminal/src/androidTest/java/io/nyxchat/terminal"
        )
        code = (source / (name + ".kt")).read_text(encoding="utf-8")
        methods = re.findall(r"^\s*@Test\s+fun\s+(\w+)\s*\(", code, re.M)
        if not methods or len(methods) != len(re.findall(r"^\s*@Test\b", code, re.M)):
            raise ValueError(f"Check test declarations in {name}")
        if method and method not in methods:
            raise ValueError(f"Unknown test {target}")
        for test in ([method] if method else methods):
            key = package + name + "#" + test
            if key in cases:
                raise ValueError(f"Repeated target {key}")
            cases.add(key)
    return cases


def verify(log, expected):
    passed = Counter()
    fields = {}
    for line in log.splitlines():
        match = re.fullmatch(r"INSTRUMENTATION_STATUS: (class|test)=(.+)", line)
        if match:
            fields[match[1]] = match[2]
        if line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            status = line.split()[-1]
            key = fields.get("class", "?") + "#" + fields.get("test", "?")
            if status == "0":
                passed[key] += 1
            elif status != "1":
                raise ValueError(f"{key} returned status {status}")
            fields.clear()
    count = len(expected)
    if passed != Counter(expected):
        missing = sorted(expected - passed.keys())
        extra = sorted(passed.keys() - expected)
        duplicates = [name for name, n in passed.items() if n > 1]
        raise ValueError(f"Missing {missing}, unexpected {extra}, duplicates {duplicates}")
    lines = log.strip().splitlines()
    noun = "test" if count == 1 else "tests"
    if lines.count(f"OK ({count} {noun})") != 1 or lines[-1] != "INSTRUMENTATION_CODE: -1":
        raise ValueError("Missing or invalid instrumentation summary")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("suite", choices=SUITES)
    parser.add_argument("log", nargs="?", type=Path, help="UTF-8 instrumentation log to verify")
    args = parser.parse_args()
    targets = SUITES[args.suite]
    try:
        expected = expected_cases(targets)
        if args.log is None:
            print(",".join(package_for(target.partition("#")[0]) + target for target in targets))
        else:
            verify(args.log.read_text(encoding="utf-8-sig"), expected)
            print(f"{args.suite}: {len(expected)} distinct tests passed")
    except (OSError, ValueError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
