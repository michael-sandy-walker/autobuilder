import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import re
import sys
import threading
from urllib.request import Request, urlopen

run = Path(sys.argv[1])
fixture = Path('/tmp/autobuilder-shadow-cashbook-AAffk8/output/src/main/java/org/cashbook/ledger')
entry = (fixture / 'Entry.java').read_text()
ledger = (fixture / 'Ledger.java').read_text()
lock = threading.Lock()
rejected_entry = True

def scripted_answer(prompt):
    extension = 'Current SubGoal: Extend Entry' in prompt
    first = 'Current SubGoal: Create Entry' in prompt
    if 'There is currently no active subgoal' in prompt and '(none)' in prompt and '#SubGoalAppend' in prompt:
        return 'two-goal plan', ('PlanRationale: Add Entry and then its memo accessor.\n#SubGoalAppend\n'
                                '- Create Entry in package org.cashbook.ledger with validation and memo normalization.\n'
                                'Criteria:\n* Entry validates account and amount and normalizes null memo.\n'
                                '- Extend Entry with a memoLength() method that returns the number of characters in the normalized memo.\n'
                                'Criteria:\n* Entry.memoLength() returns the normalized memo length.\n'
                                'Message: Implement the Entry contract in two cuts.')
    if 'or one or more #delete directives' in prompt.lower() and (extension or first):
        source = entry
        if extension:
            source = entry.rsplit('}', 1)[0] + '    public int memoLength() { return memo.length(); }\n}\n'
        return ('second edit' if extension else 'first edit'), f'```java [src/main/java/org/cashbook/ledger/Entry.java]\n{source}\n```'
    if 'MutationAcceptanceState: ACCEPTED, REJECTED or NOT_EVALUATED' in prompt and (extension or first):
        checks = [f'[{index}] ✓ {line}' for index, line in re.findall(r'^\[(\d+)\] ✓ or ✗ (.*)$', prompt, re.M)]
        return 'accept ' + ('second edit' if extension else 'first edit'), '\n'.join([
            'Score: 0.96', 'MutationAcceptanceState: ACCEPTED', 'GoalProgressState: FULFILLED',
            'CriteriaCheck:', *checks, 'Message: The proposed source implements the active requirement.'])
    return None


class Handler(BaseHTTPRequestHandler):
    def do_POST(self):
        if self.headers.get('Transfer-Encoding', '').lower() == 'chunked':
            chunks = []
            while size := int(self.rfile.readline().split(b';', 1)[0].strip(), 16):
                chunks.append(self.rfile.read(size))
                self.rfile.readline()
            self.rfile.readline()
            raw = b''.join(chunks)
        else:
            raw = self.rfile.read(int(self.headers['Content-Length']))
        request = json.loads(raw)
        prompt = '\n'.join(message['content'] for message in request['messages'] if message['role'] == 'user')
        with lock:
            scripted = scripted_answer(prompt)
        if scripted:
            label, response = scripted
            print(label, flush=True)
            result = json.dumps({'choices': [{'index': 0, 'message': {'role': 'assistant', 'content': response}, 'finish_reason': 'stop'}]}).encode()
        else:
            try:
                with urlopen(Request('http://127.0.0.1:11434/v1/chat/completions', data=raw, headers={'Content-Type': 'application/json'}), timeout=180) as upstream:
                    result = upstream.read()
            except Exception as error:
                self.send_error(502, str(error))
                return
        self.send_response(200)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(result)))
        self.end_headers()
        self.wfile.write(result)

with ThreadingHTTPServer(('127.0.0.1', 0), Handler) as server:
    (run / 'proxy-port').write_text(str(server.server_port))
    server.serve_forever()
