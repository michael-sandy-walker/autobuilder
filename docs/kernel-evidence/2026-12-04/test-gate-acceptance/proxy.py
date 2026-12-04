"""Scripted model for the T4-KI test-gate run: an accepted buggy Ledger, then a correct one the evaluator rejects."""
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import re
import sys
import threading
from urllib.request import Request, urlopen

run = Path(sys.argv[1])
fixture = Path(sys.argv[2])
entry = (fixture / 'Entry.java').read_text()
ledger = (fixture / 'Ledger.java').read_text()
buggy = ledger.replace('sum += e.amountCents();', 'sum += Math.abs(e.amountCents());')
assert buggy != ledger
lock = threading.Lock()

def block(path, source):
    return f'```java [src/main/java/org/cashbook/ledger/{path}]\n{source}\n```'

def scripted_answer(prompt):
    first = 'Current SubGoal: Create Entry and Ledger' in prompt
    repair = "Current SubGoal: [BUILD_FIX] Make the project's own test suite pass" in prompt
    if 'There is currently no active subgoal' in prompt and '(none)' in prompt and '#SubGoalAppend' in prompt \
            and not first and not repair:
        return 'plan', ('PlanRationale: Both classes together.\n#SubGoalAppend\n'
                        '- Create Entry and Ledger in package org.cashbook.ledger under src/main/java.\n'
                        'Criteria:\n* Entry and Ledger exist with the specified operations.\n'
                        'Message: Build the ledger.')
    if 'or one or more #delete directives' in prompt.lower():
        if repair:
            return 'correct ledger', block('Ledger.java', ledger)
        if first:
            return 'entry and buggy ledger', block('Entry.java', entry) + '\n\n' + block('Ledger.java', buggy)
    if 'MutationAcceptanceState: ACCEPTED, REJECTED or NOT_EVALUATED' in prompt and (first or repair):
        accepted = first
        mark = '✓' if accepted else '✗'
        checks = [f'[{index}] {mark} {line}' for index, line in re.findall(r'^\[(\d+)\] ✓ or ✗ (.*)$', prompt, re.M)]
        state = 'ACCEPTED' if accepted else 'REJECTED'
        return f'evaluate {state}', '\n'.join([
            f'Score: {0.95 if accepted else 0.2}', f'MutationAcceptanceState: {state}',
            f'GoalProgressState: {"FULFILLED" if accepted else "STAGNATING"}', 'CriteriaCheck:', *checks,
            'Message: ' + ('Entry and Ledger are in place.' if accepted else 'Scripted rejection of the suite repair.')])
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
        prompt = '\n'.join(m['content'] for m in request['messages'] if m['role'] == 'user')
        with lock:
            scripted = scripted_answer(prompt)
        if scripted:
            label, response = scripted
            print(label, flush=True)
            result = json.dumps({'choices': [{'index': 0, 'message': {'role': 'assistant', 'content': response},
                                              'finish_reason': 'stop'}]}).encode()
        else:
            print('upstream ' + prompt[:80].replace('\n', ' '), flush=True)
            try:
                with urlopen(Request('http://127.0.0.1:11434/v1/chat/completions', data=raw,
                                     headers={'Content-Type': 'application/json'}), timeout=300) as upstream:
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
