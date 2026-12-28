import os
import sys
import unittest
import urllib.error
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import updater


class UpdaterConfigurationTests(unittest.TestCase):
    def test_invalid_update_interval_uses_safe_default(self):
        with mock.patch.dict(os.environ, {"KX_UPDATE_INTERVAL_HOURS": "invalid"}):
            self.assertEqual(updater.configured_interval_seconds(), 24 * 3600)

    def test_update_interval_is_bounded(self):
        with mock.patch.dict(os.environ, {"KX_UPDATE_INTERVAL_HOURS": "-50"}):
            self.assertEqual(updater.configured_interval_seconds(), 3600)
        with mock.patch.dict(os.environ, {"KX_UPDATE_INTERVAL_HOURS": "9999"}):
            self.assertEqual(updater.configured_interval_seconds(), 168 * 3600)

    def test_invalid_branch_is_rejected_before_network_request(self):
        with mock.patch.object(updater, "BRANCH", "../outside"), \
             mock.patch.object(updater, "request") as request:
            with self.assertRaises(RuntimeError):
                updater.fetch_latest()
        request.assert_not_called()

    def test_branch_slashes_are_url_encoded(self):
        expected = "a" * 40
        with mock.patch.object(updater, "BRANCH", "feature/pi-orcaslicer"), \
             mock.patch.object(updater, "request", return_value=((f'{{"sha":"{expected}"}}').encode(), {})) as request:
            self.assertEqual(updater.fetch_latest(), (updater.REPO, expected))
        self.assertIn("commits/feature%2Fpi-orcaslicer", request.call_args.args[0])

    def test_latest_commit_requires_full_git_sha(self):
        with mock.patch.object(updater, "request", return_value=(b'{"sha":"not-a-real-sha"}', {})):
            with self.assertRaises(RuntimeError):
                updater.fetch_latest()

    def test_latest_commit_accepts_full_git_sha(self):
        expected = "a" * 40
        with mock.patch.object(updater, "request", return_value=((f'{{"sha":"{expected}"}}').encode(), {})):
            self.assertEqual(updater.fetch_latest(), (updater.REPO, expected))


    def test_primary_repository_preferred_and_same_auth(self):
        expected = "b" * 40
        result = (f'{{"sha":"{expected}"}}'.encode(), {})
        with mock.patch.object(updater, "TOKEN", "test-token"), mock.patch.object(updater, "request", return_value=result) as request:
            self.assertEqual(updater.fetch_latest(), ("mylan52/AnyControl", expected))
        request.assert_called_once()
        self.assertIn("/mylan52/AnyControl/commits/",request.call_args.args[0])
        self.assertEqual(request.call_args.args[1]["Authorization"],"Bearer test-token")

    def test_only_404_falls_back_to_old_repository_with_encoded_branch_auth(self):
        expected = "b" * 40
        not_found = urllib.error.HTTPError("https://api.github.com/",404,"Not found",{},None)
        with mock.patch.object(updater, "BRANCH", "feature/test"), mock.patch.object(updater, "TOKEN", "test-token"), \
             mock.patch.object(updater, "request", side_effect=[not_found,(f'{{"sha":"{expected}"}}'.encode(),{})]) as request:
            self.assertEqual(updater.fetch_latest(), ("mylan52/KobraXRemote",expected))
        self.assertEqual([call.args[0] for call in request.call_args_list],[
            "https://api.github.com/repos/mylan52/AnyControl/commits/feature%2Ftest",
            "https://api.github.com/repos/mylan52/KobraXRemote/commits/feature%2Ftest"])
        self.assertTrue(all(call.args[1]["Authorization"]=="Bearer test-token" for call in request.call_args_list))

    def test_no_fallback_on_auth_rate_limit_server_network_or_malformed(self):
        for error in [urllib.error.HTTPError("https://api.github.com/",status,"failure",{},None) for status in (401,403,429,500,503)] + [urllib.error.URLError("offline"),TimeoutError()]:
            with self.subTest(error=error), mock.patch.object(updater,"request",side_effect=error) as request:
                with self.assertRaises((urllib.error.URLError,TimeoutError)):
                    updater.fetch_latest()
                request.assert_called_once()
        for raw in (b"[]",b'{"sha":"short"}',b"not-json"):
            with mock.patch.object(updater,"request",return_value=(raw,{})) as request:
                with self.assertRaises((RuntimeError,ValueError)):
                    updater.fetch_latest()
                request.assert_called_once()

    def test_archive_uses_exact_resolved_repository_and_sha_no_fallback(self):
        sha="c"*40
        for repo in (updater.REPO,updater.LEGACY_REPO):
            # Reject the archive download before any filesystem or Supervisor action.
            error=urllib.error.HTTPError("https://api.github.com/",404,"missing",{},None)
            with mock.patch.object(updater,"request",side_effect=error) as request, mock.patch.object(updater,"TOKEN","test-token"):
                with self.assertRaises(urllib.error.HTTPError):
                    updater.install_commit(repo,sha)
                request.assert_called_once_with(f"https://api.github.com/repos/{repo}/zipball/{sha}",updater.github_headers(),timeout=180)
        with mock.patch.object(updater,"request") as request:
            for repo,revision in (("elsewhere/repo",sha),(updater.REPO,"main"),(updater.REPO,"../invalid")):
                with self.assertRaises(RuntimeError):
                    updater.install_commit(repo,revision)
            request.assert_not_called()

    def test_check_once_uses_resolved_archive_and_preserves_pending_state(self):
        sha="d"*40
        for repo in (updater.REPO,updater.LEGACY_REPO):
            with mock.patch.object(updater,"fetch_latest",return_value=(repo,sha)), \
                 mock.patch.object(updater,"current_state",return_value={}), mock.patch.object(updater,"save_state") as save, \
                 mock.patch.object(updater,"install_commit") as install, mock.patch.object(updater,"rebuild") as rebuild:
                updater.check_once()
                install.assert_called_once_with(repo,sha)
                rebuild.assert_called_once()
                self.assertEqual([c.args[0]["status"] for c in save.call_args_list],["rebuild_pending","rebuilt"])
                self.assertTrue(all(c.args[0]["commit"]==sha for c in save.call_args_list))
        with mock.patch.object(updater,"fetch_latest",return_value=(updater.REPO,sha)), \
             mock.patch.object(updater,"current_state",return_value={"commit":sha,"status":"rebuild_pending"}), \
             mock.patch.object(updater,"save_state") as save, mock.patch.object(updater,"install_commit") as install, \
             mock.patch.object(updater,"rebuild") as rebuild:
            updater.check_once()
            install.assert_not_called()
            rebuild.assert_called_once()
            self.assertEqual(save.call_args.args[0]["status"],"rebuilt")


if __name__ == "__main__":
    unittest.main()
