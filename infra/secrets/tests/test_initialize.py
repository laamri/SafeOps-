"""Offline tests only: fakes never use AWS credentials or contact AWS endpoints."""
import contextlib
import copy
import importlib.util
import io
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

PATH = Path(__file__).resolve().parents[1] / "initialize.py"
spec = importlib.util.spec_from_file_location("cloud_us4_initialize", PATH)
init = importlib.util.module_from_spec(spec)
spec.loader.exec_module(init)
init.use_account("111122223333")  # AWS documentation account: tests never depend on backend.hcl


def options(**kwargs):
    values = dict(profile="tiko", payments="disabled", mail="disabled", broker="in-cluster",
                  confirm_initialization=True, quiet_window_confirmed=True, fresh_keycloak_confirmed=True)
    values.update(kwargs)
    return SimpleNamespace(**values)


class Identity:
    def get_caller_identity(self):
        return {"Account": init.ACCOUNT, "Arn": f"arn:aws:sts::{init.ACCOUNT}:assumed-role/unit-test/session"}


class Key:
    def describe_key(self, **kwargs):
        return {"KeyMetadata": {"Arn": init.KEY_ARN, "KeyState": "Enabled"}}

    def get_key_rotation_status(self, **kwargs):
        return {"KeyRotationEnabled": True}


class Store:
    def __init__(self):
        self.values = {arn: {} for arn in init.EXPECTED_ARNS.values()}
        self.writes = []
        self.reads = []
        self.fail_smtp_once = False
        self.lose_response_once = False
        self.race = False
        self.app_inspections = 0
        self.wrong_key = False

    def describe_secret(self, SecretId):
        if SecretId == init.EXPECTED_ARNS[init.APPLICATION]:
            self.app_inspections += 1
            if self.race and self.app_inspections == 2:
                self.values[SecretId]["another-writer"] = ("{}", ["AWSCURRENT"])
        name = next(name for name, arn in init.EXPECTED_ARNS.items() if arn == SecretId)
        return {"Name": name, "ARN": SecretId,
                "KmsKeyId": "unexpected-key" if self.wrong_key else init.KEY_ARN,
                "Tags": [{"Key": "project", "Value": "tiko"}, {"Key": "lifecycle", "Value": "persistent"}],
                "VersionIdsToStages": {version: stages for version, (_, stages) in self.values[SecretId].items() if stages}}

    def list_secret_version_ids(self, SecretId, IncludeDeprecated, **kwargs):
        if IncludeDeprecated is not True:
            raise AssertionError("Deprecated versions must be inspected")
        return {"Versions": [{"VersionId": version, "VersionStages": stages}
                             for version, (_, stages) in self.values[SecretId].items()]}

    def get_secret_value(self, SecretId, VersionId):
        self.reads.append(SecretId)
        value, stages = self.values[SecretId][VersionId]
        return {"SecretString": value, "VersionId": VersionId, "VersionStages": stages}

    def put_secret_value(self, SecretId, ClientRequestToken, SecretString):
        if SecretId not in (init.EXPECTED_ARNS[init.APPLICATION], init.EXPECTED_ARNS[init.SMTP]):
            raise AssertionError("Operator initializer attempted a database write")
        self.writes.append(SecretId)
        if SecretId == init.EXPECTED_ARNS[init.SMTP] and self.fail_smtp_once:
            self.fail_smtp_once = False
            raise RuntimeError("unit-test failure")
        existing = self.values[SecretId].get(ClientRequestToken)
        if existing and existing[0] != SecretString:
            raise RuntimeError("unit-test immutable version conflict")
        self.values[SecretId][ClientRequestToken] = (SecretString, ["AWSCURRENT"])
        if self.lose_response_once:
            self.lose_response_once = False
            raise RuntimeError("unit-test ambiguous response")
        return {"VersionId": ClientRequestToken}


class InitializationTests(unittest.TestCase):
    def setUp(self):
        self.store = Store()
        self.messages = []

    def run_init(self, settings=None, **kwargs):
        init.initialize(Identity(), Key(), self.store, settings or options(),
                        emit=self.messages.append, **kwargs)

    def test_default_plan_has_no_aws_calls_or_random_generation(self):
        output = io.StringIO()
        with patch.object(init, "clients", side_effect=AssertionError("network forbidden")), \
             patch.object(init.secrets, "token_hex", side_effect=AssertionError("random forbidden")), \
             contextlib.redirect_stdout(output):
            self.assertEqual(init.entrypoint([]), 0)
        plan = json.loads(output.getvalue())
        self.assertEqual(plan["maximumFirstWrites"], 2)
        self.assertEqual(plan["awsCalls"], 0)

    def test_write_confirmation_required_before_sdk_client_creation(self):
        with patch.object(init, "clients", side_effect=AssertionError("network forbidden")), \
             contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(init.entrypoint(["initialize"]), 1)
        self.assertFalse(self.store.writes)

    def test_all_confirmations_required(self):
        for field in ("confirm_initialization", "quiet_window_confirmed", "fresh_keycloak_confirmed"):
            with self.subTest(field=field), self.assertRaises(init.InitializationError):
                self.run_init(options(**{field: False}))
        self.assertFalse(self.store.writes)

    def test_actual_manifest_has_exact_json_properties(self):
        mapping = init.mapping_contract()
        self.assertEqual(mapping[init.APPLICATION], init.MAPPED_APPLICATION_KEYS)  # RABBITMQ_USER is stored but not mapped
        self.assertEqual(mapping[init.SMTP], init.SMTP_KEYS)
        self.assertEqual(sum(map(len, mapping.values())), 19)

    def test_swapped_properties_are_rejected_even_if_property_sets_match(self):
        import yaml
        document = yaml.safe_load(init.MAPPING.read_text())
        items = document["spec"]["data"]
        items[0]["remoteRef"]["property"], items[1]["remoteRef"]["property"] = \
            items[1]["remoteRef"]["property"], items[0]["remoteRef"]["property"]
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "mapping.yaml"
            path.write_text(yaml.safe_dump(document))
            with self.assertRaises(init.InitializationError):
                init.mapping_contract(path)

    def test_first_run_writes_only_operator_containers_and_no_values_in_output(self):
        self.run_init()
        self.assertEqual(len(self.store.writes), 2)
        payloads = [json.loads(value) for bucket in self.store.values.values() for value, _ in bucket.values()]
        application = next(p for p in payloads if "TIKO_CONTEXT_KEY" in p)
        generated = [application[k] for k in ("TIKO_CONTEXT_KEY", "KC_ADMIN_PASSWORD", "PROVIDER_CLIENT_SECRET",
                                               "PLATFORM_CLIENT_SECRET", "RABBITMQ_PASSWORD")]
        self.assertTrue(all(len(v) == 64 for v in generated))
        self.assertEqual(len(set(generated)), 5)
        self.assertTrue(all(value not in "\n".join(self.messages) for value in generated))
        self.assertFalse(any("/db/" in arn for arn in self.store.reads))

    def test_second_run_preserves_all_values_and_creates_no_versions(self):
        self.run_init()
        old = copy.deepcopy(self.store.values)
        with patch.object(init.secrets, "token_hex", side_effect=AssertionError("must not regenerate")):
            self.run_init()
        self.assertTrue(old == self.store.values)
        self.assertEqual(len(self.store.writes), 2)
        self.assertTrue(all(json.loads(line)["status"] == "retained" for line in self.messages[-2:]))

    def test_retaining_rerun_does_not_require_a_fresh_keycloak_claim(self):
        self.run_init()
        self.run_init(options(fresh_keycloak_confirmed=False))
        self.assertEqual(len(self.store.writes), 2)

    def test_sdk_clients_use_fixed_regional_tls_endpoints_and_ignore_overrides(self):
        try:
            import boto3
        except ImportError:
            self.skipTest("SDK dependencies required for this offline configuration test")
        with patch.object(boto3, "Session") as factory:
            factory.return_value.get_credentials.return_value = SimpleNamespace(method="login")
            init.clients("tiko")
        factory.assert_called_once_with(profile_name="tiko", region_name=init.REGION)
        calls = factory.return_value.client.call_args_list
        self.assertEqual(len(calls), 3)
        for call in calls:
            service = call.args[0]
            self.assertEqual(call.kwargs["endpoint_url"], f"https://{service}.{init.REGION}.amazonaws.com")
            self.assertTrue(call.kwargs["config"].ignore_configured_endpoint_urls)

    def test_deprecated_unlabeled_versions_do_not_cause_overwrite(self):
        self.run_init()
        self.store.values[init.EXPECTED_ARNS[init.APPLICATION]]["old-unlabeled-version"] = ("{}", [])
        self.run_init()
        self.assertEqual(len(self.store.writes), 2)

    def test_partial_failure_resumes_without_regenerating_application(self):
        self.store.fail_smtp_once = True
        with self.assertRaises(RuntimeError):
            self.run_init()
        old = copy.deepcopy(self.store.values[init.EXPECTED_ARNS[init.APPLICATION]])
        with patch.object(init.secrets, "token_hex", side_effect=AssertionError("must retain app")):
            self.run_init()
        self.assertTrue(old == self.store.values[init.EXPECTED_ARNS[init.APPLICATION]])
        self.assertEqual(self.store.writes.count(init.EXPECTED_ARNS[init.APPLICATION]), 1)

    def test_lost_response_resumes_from_persisted_version(self):
        self.store.lose_response_once = True
        with self.assertRaises(RuntimeError):
            self.run_init()
        old = copy.deepcopy(self.store.values[init.EXPECTED_ARNS[init.APPLICATION]])
        self.run_init()
        self.assertTrue(old == self.store.values[init.EXPECTED_ARNS[init.APPLICATION]])
        self.assertEqual(self.store.writes.count(init.EXPECTED_ARNS[init.APPLICATION]), 1)

    def test_wrong_account_or_key_stops_before_any_write(self):
        with patch.object(Identity, "get_caller_identity", return_value={"Account": "000000000000"}), \
             self.assertRaises(init.InitializationError):
            self.run_init()
        self.store.wrong_key = True
        with self.assertRaises(init.InitializationError):
            self.run_init()
        self.assertFalse(self.store.writes)

    def test_concurrent_change_stops_before_write(self):
        self.store.race = True
        with self.assertRaises(init.InitializationError):
            self.run_init()
        self.assertFalse(self.store.writes)

    def test_malformed_existing_json_is_not_replaced(self):
        arn = init.EXPECTED_ARNS[init.APPLICATION]
        for bad in ('{}', '{"TIKO_CONTEXT_KEY": null}', '{"x":1,"x":2}', 'invalid-json'):
            with self.subTest(case=bad[:1]):
                self.store.values[arn] = {"existing": (bad, ["AWSCURRENT"])}
                with self.assertRaises((init.InitializationError, json.JSONDecodeError)):
                    self.run_init()
        self.assertFalse(self.store.writes)

    def test_version_without_current_stage_is_not_treated_as_empty(self):
        self.store.values[init.EXPECTED_ARNS[init.APPLICATION]]["orphaned-version"] = ("{}", [])
        with self.assertRaises(init.InitializationError):
            self.run_init()
        self.assertFalse(self.store.writes)

    def test_optional_integration_input_and_existing_broker_are_hidden_callbacks(self):
        def hidden(name, optional=False):
            if name.startswith("STRIPE_SECRET_KEY"):
                return "sk_test_" + "a" * 24
            if name == "STRIPE_WEBHOOK_SECRET":
                return ""  # API reconciliation is allowed without webhook verification.
            return "b" * 40
        self.run_init(options(payments="stripe-test", mail="ses", broker="existing"), read_hidden=hidden)
        self.assertEqual(len(self.store.writes), 2)
        self.assertTrue(all("a" * 24 not in line and "b" * 40 not in line for line in self.messages))

    def test_live_stripe_key_refused_before_first_write(self):
        with self.assertRaises(init.InitializationError):
            self.run_init(options(payments="stripe-test"), read_hidden=lambda *a, **k: "sk_live_" + "a" * 24)
        self.assertFalse(self.store.writes)

    def test_mismatching_integration_mode_retains_existing_without_overwrite(self):
        self.run_init()
        with self.assertRaises(init.InitializationError):
            self.run_init(options(mail="ses"))
        self.assertEqual(len(self.store.writes), 2)

    def test_hidden_input_never_falls_back_to_echoing_stdin(self):
        with patch.object(init.sys.stdin, "isatty", return_value=False), \
             patch.object(init.getpass, "getpass", side_effect=AssertionError("must not prompt")), \
             self.assertRaises(init.InitializationError):
            init.hidden_input("UNIT_TEST_INPUT")

    def test_unexpected_errors_and_invalid_arguments_are_redacted(self):
        sentinel = "unit-test-sensitive-sentinel"
        for args, cause in (([], RuntimeError(sentinel)), (["--unknown", sentinel], None)):
            errors = io.StringIO()
            with contextlib.redirect_stderr(errors):
                if cause:
                    with patch.object(init, "main", side_effect=cause):
                        code = init.entrypoint(args)
                else:
                    code = init.entrypoint(args)
            self.assertEqual(code, 1)
            self.assertNotIn(sentinel, errors.getvalue())

    def test_metadata_check_never_reads_values_or_writes(self):
        with patch.object(init, "clients", return_value=(Identity(), Key(), self.store)), \
             contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(init.entrypoint(["check"]), 0)
        self.assertFalse(self.store.reads or self.store.writes)

    def test_expect_empty_rejects_any_version_without_reading_values(self):
        self.store.values[init.EXPECTED_ARNS[init.APPLICATION]]["unexpected"]=("{}",["AWSCURRENT"])
        with patch.object(init,"clients",return_value=(Identity(),Key(),self.store)), \
             contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(init.entrypoint(["check","--expect-empty"]),1)
        self.assertFalse(self.store.reads or self.store.writes)

    def test_sdk_rejects_static_or_missing_credentials(self):
        try:
            import boto3
        except ImportError:
            self.skipTest("SDK dependencies required")
        for method in ("env","shared-credentials-file",None):
            with self.subTest(method=method),patch.object(boto3,"Session") as factory:
                factory.return_value.get_credentials.return_value=SimpleNamespace(method=method)
                with self.assertRaises(init.InitializationError):
                    init.clients("tiko")
                factory.return_value.client.assert_not_called()

    def test_version_pagination_includes_unlabeled_versions(self):
        class Pages:
            def list_secret_version_ids(self, **kwargs):
                if "NextToken" not in kwargs:
                    return {"Versions": [{"VersionId": "current", "VersionStages": ["AWSCURRENT"]}], "NextToken": "page2"}
                return {"Versions": [{"VersionId": "unlabeled", "VersionStages": []}]}
        self.assertEqual(len(init.versions(Pages(), "unit-test-arn")), 2)


if __name__ == "__main__":
    unittest.main()
