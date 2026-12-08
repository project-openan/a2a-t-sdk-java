# Copyright (c) 2026 Huawei Technologies Co., Ltd.
# All Rights Reserved.
#
# SPDX-License-Identifier: Apache-2.0
#
#    Licensed under the Apache License, Version 2.0 (the "License"); you may
#    not use this file except in compliance with the License. You may obtain
#    a copy of the License at
#
#         http://www.apache.org/licenses/LICENSE-2.0
#
#    Unless required by applicable law or agreed to in writing, software
#    distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
#    WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
#    License for the specific language governing permissions and limitations
#    under the License.

import importlib.util
import json
import unittest
from pathlib import Path


TOOL_PATH = Path(__file__).parents[3] / "tools" / "outputJsonToCsv.py"
SPEC = importlib.util.spec_from_file_location("output_json_to_csv", TOOL_PATH)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class OutputJsonToCsvTest(unittest.TestCase):
    @staticmethod
    def row_with_llm_calls(calls):
        records = [
            {
                "id": "case-1",
                "output": {
                    "interactions": [
                        {"type": "API", "request": {}, "response": {}},
                        *({"type": "LLM", **call} for call in calls),
                    ]
                },
            }
        ]
        rows, max_steps = MODULE.records_to_rows(records)
        assert max_steps == 1
        return rows[0]

    def test_zero_llm_calls_remain_empty_arrays(self):
        row = self.row_with_llm_calls([])

        self.assertEqual([], json.loads(row["step1_llm_requests"]))
        self.assertEqual([], json.loads(row["step1_llm_responses"]))

    def test_one_llm_call_collapses_to_bare_objects(self):
        row = self.row_with_llm_calls([{"request": {"model": "qwen"}, "response": {"content": "{}"}}])

        self.assertEqual({"model": "qwen"}, json.loads(row["step1_llm_requests"]))
        self.assertEqual({"content": "{}"}, json.loads(row["step1_llm_responses"]))

    def test_multiple_llm_calls_remain_arrays_in_order(self):
        row = self.row_with_llm_calls(
            [
                {"request": {"attempt": 1}, "response": {"content": "first"}},
                {"request": {"attempt": 2}, "response": {"content": "second"}},
            ]
        )

        self.assertEqual([{"attempt": 1}, {"attempt": 2}], json.loads(row["step1_llm_requests"]))
        self.assertEqual(
            [{"content": "first"}, {"content": "second"}],
            json.loads(row["step1_llm_responses"]),
        )


if __name__ == "__main__":
    unittest.main()
