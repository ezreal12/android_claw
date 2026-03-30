# DevTools MCP Testing Troubleshooting Guide

This guide covers common issues and solutions for DevTools MCP-based UI testing.

---

## Issue 1: Timeout Errors ("Wait timed out after Xms")

### Symptom
```
Error: timeout waiting for text "Expected Text"
```

### Root Causes
1. **Wrong text content** - Text doesn't exactly match (spacing, case, punctuation)
2. **Slow page load** - Page taking longer than timeout to load
3. **Element not rendered** - Dynamic content hasn't loaded yet
4. **Wrong selector** - Looking for wrong element or text
5. **Network throttling** - Slow network conditions

### Solution Steps

#### Step 1: Verify Text Exists
```python
# Get current page state
take_snapshot()
# Manually search in output for exact text match
# Check for: extra spaces, line breaks, capitalization differences
```

#### Step 2: Increase Timeout Gradually
```python
# Current (5 seconds) → increase to 10 seconds
wait_for(text="Expected Text", timeout=10000)

# If still fails → increase to 30 seconds
wait_for(text="Expected Text", timeout=30000)

# Maximum timeout: 100 seconds
wait_for(text="Expected Text", timeout=100000)
```

#### Step 3: Check for Partial Match
```python
# If exact text unavailable, wait for part of text
wait_for(text="partial text", timeout=10000)
# Example: "Loading complete" → wait for "complete" or "Loading"
```

#### Step 4: Check Network Conditions
```python
# Disable network throttling if enabled
emulate(networkConditions="No emulation")

# Or check if API is actually being called
list_network_requests(resourceTypes=["fetch"])
# Review response status and timing
```

#### Step 5: Wait for Related Content
```python
# Sometimes need to wait for prerequisite content to load first
wait_for(text="Initial content", timeout=5000)
# Then interact
click(uid="load_button")
# Then wait for final content
wait_for(text="Final content", timeout=10000)
```

#### Step 6: Use JavaScript Check (Last Resort)
```python
# Wait for specific DOM condition
evaluate_script(function="""() => {
  return document.querySelectorAll('button[disabled]').length === 0;
}""")
# Returns: false if buttons still disabled, true when enabled
```

---

## Issue 2: Element Not Found / Cannot Click

### Symptom
```
Error: Cannot find element with uid "some_uid"
or
Click failed: element not visible
```

### Root Causes
1. **Wrong UID** - Using outdated or incorrect element UID
2. **Element not visible** - CSS `display: none` or `visibility: hidden`
3. **Element hidden behind overlay** - Modal or other element blocking
4. **Element not yet rendered** - Dynamic content not loaded
5. **Element inside scrollable container** - Need to scroll to element

### Solution Steps

#### Step 1: Recapture Snapshot
```python
# Page state changes → UIDs may be invalid
take_snapshot()
# Look for element by: text content, class name, or ID
# Find correct UID for target element
```

#### Step 2: Check Element Visibility
```python
# In snapshot, look for visibility indicators:
# - If element appears in snapshot = element exists in DOM
# - If element missing = element not rendered yet

# If visible in snapshot but click fails:
# Wait for page to fully load
wait_for(text="Page loaded", timeout=5000)
# Retry click
click(uid="verified_uid")
```

#### Step 3: Scroll to Element
```python
# If element exists but off-screen:
press_key("End")  # Scroll to bottom
# or
press_key("Home")  # Scroll to top
# or navigate to section first
navigate_page(url="https://localhost/section#element")

# Then retry click
click(uid="element_uid")
```

#### Step 4: Wait for Element to Render
```python
# Element may be lazy-loaded or dynamic
# Wait for related content first
wait_for(text="Related section", timeout=10000)

# Then recapture snapshot
take_snapshot()

# Find newly rendered element and click
click(uid="newly_rendered_uid")
```

#### Step 5: Check for Overlay
```python
# Take screenshot to visually verify
take_screenshot()
# Look for modal, popup, or overlay blocking element

# If found, close overlay first
click(uid="close_modal_button")
# or press escape
press_key("Escape")

# Then retry original click
click(uid="target_element")
```

#### Step 6: Direct JavaScript Click (Last Resort)
```python
# Use JavaScript to click directly
evaluate_script(function="""() => {
  // Find element by class, ID, or selector
  const element = document.querySelector('.target-class');
  if (element) {
    element.click();
    return 'Clicked successfully';
  }
  return 'Element not found';
}""")
```

---

## Issue 3: JavaScript Errors in Console

### Symptom
```
list_console_messages(types=["error"]) returns:
[
  {"msgid": 0, "text": "Cannot read property 'x' of undefined", ...},
  {"msgid": 1, "text": "Failed to fetch...", ...}
]
```

### Root Causes
1. **Missing data** - API response missing required fields
2. **Component logic error** - Bug in JavaScript/React code
3. **Missing DOM element** - Code tries to access element that doesn't exist
4. **Unhandled async error** - Promise rejection or fetch error
5. **Invalid configuration** - Missing environment variables or setup

### Solution Steps

#### Step 1: Identify Error Type
```python
# Get error details
errors = list_console_messages(types=["error"])
error = get_console_message(msgid=errors[0]['msgid'])
# error.text contains full error message and stack trace
```

#### Step 2: Categorize Error
```
Category A: "Cannot read property 'x' of undefined"
  → Component trying to access data that doesn't exist
  → Fix: Ensure API returns required fields

Category B: "Failed to fetch" or "Network error"
  → API call failed
  → Fix: Check API endpoint and response

Category C: "Uncaught ReferenceError: x is not defined"
  → Code references undefined variable
  → Fix: Check component props or state initialization

Category D: "TypeError: element.addEventListener is not a function"
  → Code tries to call method on non-element
  → Fix: Verify element exists and is correct type
```

#### Step 3: Verify API Response
```python
# Check what API actually returned
requests = list_network_requests(resourceTypes=["fetch"])
for req in requests:
  details = get_network_request(reqid=req['id'])
  if details['status'] != 200:
    print(f"API Error: {details['url']} returned {details['status']}")
    print(f"Response: {details['response']}")
  else:
    print(f"API OK: {details['url']} status 200")
    print(f"Response body: {details['response']}")
```

#### Step 4: Compare Expected vs Actual
```python
# Expected data structure:
# {
#   "user": {
#     "name": "John",
#     "email": "john@example.com"
#   }
# }

# Actual data structure (from API):
# {
#   "userData": {
#     "userName": "John"
#   }
#   // Missing "email" field!
# }

# Fix: Either update API to return correct structure
#      OR update component to handle different structure
```

#### Step 5: Check DOM Element Existence
```python
# If error mentions missing DOM element:
evaluate_script(function="""() => {
  const elements = {
    formElement: document.getElementById('form'),
    submitButton: document.querySelector('.submit-btn'),
    emailInput: document.querySelector('input[name="email"]')
  };

  const missing = Object.keys(elements)
    .filter(key => !elements[key])
    .map(key => key);

  return missing.length > 0 ?
    `Missing: ${missing.join(', ')}` :
    'All elements exist';
}""")
```

#### Step 6: Verify Component State
```python
# Check if React component state is initialized correctly
evaluate_script(function="""() => {
  // For React apps, check component state
  // This depends on how app exposes state (window.__state, etc.)

  // Example for custom state:
  const state = window.appState || {};
  return {
    isLoading: state.isLoading,
    data: state.data,
    error: state.error
  };
}""")
```

#### Step 7: Fix the Root Cause
```python
# After identifying root cause:

# Option A: If API response is wrong
# → Fix backend API endpoint to return correct data

# Option B: If component code is wrong
# → Fix React component to handle null/undefined safely

# Option C: If element missing
# → Ensure HTML renders element before referencing it

# Option D: If timing issue
# → Add loading state and wait before using data
```

#### Step 8: Verify Error Is Gone
```python
# After fix, reload and test again
navigate_page(type="reload")

# Perform interaction again
wait_for(text="page loaded", timeout=5000)
click(uid="button_uid")

# Check console again
errors = list_console_messages(types=["error"])
assert len(errors) == 0, "Errors still present!"

print("✅ No errors in console")
```

---

## Issue 4: Wrong Page State / Unintended Behavior

### Symptom
```
Interaction completed but:
- Form field shows wrong value
- Button has wrong text
- Page navigated to wrong URL
- Data displayed incorrectly
```

### Root Causes
1. **API returned wrong data** - Backend issue
2. **Stale UI state** - Form/page not updated after action
3. **Race condition** - Multiple updates happening simultaneously
4. **Component not re-rendering** - React state update failed
5. **User input mishandled** - Form value not captured correctly

### Solution Steps

#### Step 1: Capture Current State
```python
# Screenshot of actual state
take_screenshot()

# HTML tree for detailed inspection
snapshot = take_snapshot()

# Compare with expected state:
# Expected: Email field = "test@example.com"
# Actual: Email field = "test@example." (incomplete!)
```

#### Step 2: Check Form Field Values
```python
# Verify what's actually in form fields
evaluate_script(function="""() => {
  return {
    emailValue: document.querySelector('#email').value,
    passwordValue: document.querySelector('#password').value,
    formValues: new FormData(document.querySelector('form'))
  };
}""")
```

#### Step 3: Verify API Response Data
```python
# Check if API returned correct data
requests = list_network_requests(resourceTypes=["fetch"])
latest_api = get_network_request(reqid=requests[-1]['id'])

print(f"API Status: {latest_api['status']}")
print(f"API Response: {latest_api['response']}")

# If status not 200 or response is empty:
# → API failed, form state not updated
```

#### Step 4: Check for Form Validation Errors
```python
# Form may not have submitted due to validation
evaluate_script(function="""() => {
  const form = document.querySelector('form');
  const isValid = form.checkValidity();
  const errors = [];

  // Check all inputs for validity
  form.querySelectorAll('input, select, textarea').forEach(field => {
    if (!field.checkValidity()) {
      errors.push({
        name: field.name,
        value: field.value,
        error: field.validationMessage
      });
    }
  });

  return {
    formValid: isValid,
    invalidFields: errors
  };
}""")
```

#### Step 5: Check for Pending API Calls
```python
# May be waiting for API response
# Check network requests timing
requests = list_network_requests()

# Look for "pending" status requests
pending = [r for r in requests if r.get('status') is None]

if pending:
  print(f"Waiting for {len(pending)} requests to complete")
  wait_for(text="Done loading", timeout=10000)  # Wait longer
  take_snapshot()
```

#### Step 6: Verify Component Re-render
```python
# For React apps, check if component re-rendered
evaluate_script(function="""() => {
  // Check if DOM has changed since action
  const timestamps = document.querySelectorAll('[data-rendered-at]');
  const latestRender = Math.max(
    ...Array.from(timestamps).map(el =>
      parseInt(el.getAttribute('data-rendered-at'), 10)
    )
  );

  const now = Date.now();
  const timeSinceRender = (now - latestRender) / 1000;

  return {
    lastRenderSeconds: timeSinceRender.toFixed(1),
    componentUpdated: timeSinceRender < 5  // Updated in last 5 seconds
  };
}""")
```

#### Step 7: Wait for State Update
```python
# If state is being updated asynchronously:
# Wait longer before verifying
wait_for(text="operation complete", timeout=10000)

# Then re-check values
evaluate_script(function="""() => {
  return {
    currentEmail: document.querySelector('#email').value,
    currentStatus: document.querySelector('.status').textContent
  };
}""")
```

#### Step 8: Test Interaction Flow Again
```python
# Full retry with explicit waits:

# 1. Fill form
fill(uid="email_field", value="test@example.com")
wait_for(text="Field populated", timeout=2000)  # Explicit wait

# 2. Click submit
click(uid="submit_button")

# 3. Wait for response
wait_for(text="Success", timeout=10000)

# 4. Verify all state
take_screenshot()
list_console_messages(types=["error"])
list_network_requests(resourceTypes=["fetch"])
```

---

## Issue 5: Timeout & MCP Connection Issues

### Symptom
```
Error: "Timeout waiting for text..."
Error: "Browser already running"
Error: "Connection refused"
Error: "Timeout waiting for browser response"
```

### Progressive Resolution Strategy

MCP 오류가 발생하면 다음 순서대로 조치를 시도하세요:

#### Step 1: Verify & Increase Timeout (타임아웃 오류 반복 시 필수)

```python
# 현재 상황 파악
take_snapshot()
take_screenshot()

# 타임아웃값을 단계적으로 증대 (권장 순서)
wait_for(text="expected text", timeout=10000)   # 10초
wait_for(text="expected text", timeout=30000)   # 30초
wait_for(text="expected text", timeout=100000)  # 100초 (최대)
```

#### Step 2: Re-verify XPath & HTML Selectors

```python
# 스냅샷에서 올바른 선택자 확인
snapshot = take_snapshot()
# 스냅샷 출력에서:
# - 정확한 element UID 찾기
# - text content 정확히 매칭하기 (공백, 대소문자 포함)
# - XPath 구성 재검증

# 올바른 선택자로 재시도
click(uid="correct_uid")
wait_for(text="exact text match", timeout=100000)
```

#### Step 3: Use JavaScript Direct Execution (타임아웃 계속 반복 시)

```python
# evaluate_script()로 DOM 직접 조작
evaluate_script(function="""() => {
  // 예: 폼 필드에 값 설정
  document.querySelector('#email').value = 'test@example.com';
  document.querySelector('#email').dispatchEvent(new Event('change'));

  // 예: 버튼 클릭
  document.querySelector('.submit-btn').click();

  return 'DOM manipulation completed';
}""")

# 결과 확인
take_screenshot()
list_console_messages(types=["error"])
```

#### Step 4: Restart Browser (모든 방법 실패 시 최후 수단)

```python
# 브라우저만 재시작 (MCP 서비스는 유지)
close_page(pageIdx=0)
new_page(url="https://localhost")

# 재연결 확인
take_snapshot()
```

### Troubleshooting Checklist

각 단계를 시도할 때마다:
```
1. take_snapshot() - 현재 상태 파악
2. take_screenshot() - 시각적 확인
3. list_console_messages(types=["error"]) - 에러 확인
4. list_network_requests() - API 호출 상태 확인
```

만약 진행 중 다음 증상이 보이면 Step 4로 이동:
- 타임아웃 계속 반복 (Step 1, 2 재시도 후에도)
- evaluate_script() 사용 후에도 DOM 반영 안 됨
- "Browser already running" 에러 (Step 4 필요)

---

## General Debugging Workflow

When stuck, follow this systematic approach:

```
1. CAPTURE STATE
   take_screenshot()
   take_snapshot()

2. CHECK FOR ERRORS
   list_console_messages(types=["error"])
   list_network_requests()

3. INSPECT SPECIFIC ELEMENT/CALL
   get_console_message(msgid=X)
   get_network_request(reqid=Y)

4. VERIFY ASSUMPTIONS
   evaluate_script(...)  # Check DOM state directly

5. ADJUST AND RETRY
   - Fix timeout (increase to 10x current)
   - Fix selector (use correct UID from snapshot)
   - Fix interaction (try fill instead of click, etc.)
   - Wait for prerequisite (wait for parent content first)

6. VERIFY SUCCESS
   take_screenshot()
   list_console_messages(types=["error"])  # Must be empty
   list_network_requests()  # Check status codes
```

---

## Verification Checklist Before Claiming Success

Always verify:

```
✅ Visual Check
   - take_screenshot() shows expected UI
   - Compare with previous screenshot if available

✅ No Errors
   - list_console_messages(types=["error"]) returns empty list
   - All warnings investigated

✅ API Success
   - list_network_requests() shows status 200 for API calls
   - Response body contains expected data

✅ Data Rendering
   - evaluate_script() confirms data in DOM
   - Form fields contain correct values

✅ Consistency
   - Interaction repeats successfully 2-3 times
   - Not intermittent or timing-dependent

Only after all checks pass = work is "complete"
```
