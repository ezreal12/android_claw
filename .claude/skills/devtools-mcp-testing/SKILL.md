---
name: devtools-mcp-testing
description: This skill enforces strict DevTools MCP-based testing and verification for all frontend features. It ensures that UI functionality is validated exclusively through Chrome DevTools MCP interactions, with real-time screenshot and JavaScript console monitoring. Use this skill when testing any feature that has frontend UI components, ensuring that work is never considered complete until all tests pass without errors in DevTools MCP.
---

# DevTools MCP Testing

## Overview

DevTools MCP Testing is a rigorous testing methodology for frontend UI features that mandates exclusive use of Chrome DevTools MCP for validation. This skill ensures that any feature with frontend components—whether full-stack or frontend-only—undergoes comprehensive testing through actual browser interactions with continuous verification of rendering, API calls, and JavaScript console output.

**Core principle:** No frontend feature is considered complete until verified working in DevTools MCP. Curl tests, unit tests, or any alternative validation method cannot substitute for this verification.

## When to Use This Skill

Use this skill whenever:
- Implementing or modifying frontend UI components
- Building features with frontend and backend integration
- Fixing UI-related bugs or functionality
- Adding new frontend-only features (no backend)
- Any task with "frontendが 연동되어 있거나, 프론트엔드만 개발된 모든 기능"

**Do not use** for backend-only API features with no frontend component.

## Core Testing Workflow

### Phase 1: Initial UI Interaction Setup

Before interacting with UI elements:

1. **Capture HTML Structure**
   - Use `take_snapshot()` to get current page state with element UIDs
   - Identify target elements by their UID, class name, or XPath
   - Verify element visibility and interactability status

2. **Prepare for Interaction**
   - Wait for page load completion with `wait_for()` if needed
   - Allow 2-3 seconds for dynamic content rendering
   - Set minimum timeout to **5 seconds** for all waits
   - Use `emulate()` for network/CPU throttling if testing performance

### Phase 2: Execute UI Interactions

Perform intended interactions using appropriate DevTools MCP methods:

1. **User Input Methods**
   - `click(uid)` - Click buttons, links, or interactive elements
   - `fill(uid, value)` - Type text into input fields
   - `fill_form(elements)` - Fill multiple form fields at once
   - `press_key(key)` - Keyboard input (Enter, Tab, shortcuts like Ctrl+A)

2. **Navigation & Page Control**
   - `navigate_page(url)` - Navigate to URL or reload
   - `wait_for(text, timeout)` - Wait for specific text to appear

3. **Verification Methods**
   - `take_screenshot()` - Visual verification of rendered UI
   - `take_snapshot()` - HTML/accessibility tree for debugging
   - `list_console_messages()` - Check for JavaScript errors/warnings
   - `get_console_message(msgid)` - Detailed error inspection

### Phase 3: Real-Time Verification

After each interaction:

1. **Screenshot Evidence**
   - Capture screenshot immediately after action
   - Visually verify that UI changed as expected
   - Compare with previous screenshots if needed
   - Save as timestamped evidence

2. **JavaScript Console Monitoring**
   - Check `list_console_messages()` for errors/warnings
   - Filter by error type: `types: ["error", "warn"]`
   - Read full error details with `get_console_message()`
   - **CRITICAL**: Any error or warning = potential issue to investigate

3. **Network Activity Verification**
   - Use `list_network_requests()` to verify API calls
   - Check HTTP status codes (200 = success, 4xx/5xx = failure)
   - Review request/response payloads with `get_network_request()`
   - Verify API returns expected data structure

### Phase 4: Error Handling & Debugging

If interaction fails or errors appear, follow this escalation strategy:

**Step 1: Verify Selectors & Increase Timeout**
- xpath/html을 재확인하여 올바른 요소 선택자 검증
- 타임아웃값을 100초 이상의 최대값으로 증대 후 재시도

**Step 2: Use JavaScript Direct Execution**
- 일반적 상호작용이 실패하면 evaluate_script()로 JavaScript 직접 실행
- DOM을 직접 조작하거나 이벤트 발생

**Step 3: Last Resort - Browser Restart**
- 위 방법들이 모두 실패한 경우만 브라우저 재시작
- close_page() → new_page() 사용

자세한 각 시나리오별 가이드는 아래를 참조하세요.

#### Scenario A: Element Not Found / Cannot Click

```
Step 1: Capture current snapshot
  → take_snapshot()
  → Review element list and XPath

Step 2: Verify element exists and is visible
  → Search for element by class, ID, or text content
  → Check CSS display: none or visibility: hidden

Step 3: If element exists but unreachable
  → Scroll to element: press_key("End") or navigate to element area
  → Wait for page render: wait_for("expected text", 5000)
  → Retry interaction with correct UID
```

#### Scenario B: Timeout Errors on Wait/Interaction

```
Step 1: Identify what you're waiting for
  → Check if text/element is actually on page: take_snapshot()
  → Verify spelling/exact text match

Step 2: Increase timeout
  → Current: timeout: 5000 (5 seconds)
  → Retry with: timeout: 10000, 30000, or 100000 (100 seconds max)
  → Network throttling? Use emulate() to disable

Step 3: If still timing out
  → Element may require dynamic interaction first
  → Try clicking parent element or waiting for related content
  → Use evaluate_script() for direct DOM manipulation
```

#### Scenario C: JavaScript Errors in Console

```
Step 1: Identify error type
  → list_console_messages(types: ["error"])
  → Check full error: get_console_message(msgid)
  → Note: Warnings are NOT blockers, errors ARE

Step 2: Investigate error source
  → Is error in your code? → Check component logic
  → Is error in API response? → Verify API response data
  → Is error from missing element? → Element may not have rendered yet

Step 3: Resolve error
  → Fix underlying code issue
  → OR wait longer for async operations
  → OR provide missing data/mock
  → Retry interaction and verify error is gone
```

#### Scenario D: Unintended Behavior (Interaction Succeeded But Wrong Result)

```
Step 1: Capture evidence
  → take_screenshot() - Save current state
  → take_snapshot() - Get HTML tree for debugging

Step 2: Compare with expected behavior
  → What should have happened?
  → What actually happened?
  → Is API call correct? → list_network_requests()
  → Is data rendering correctly? → Inspect element HTML

Step 3: Debug interaction
  → If form field value is wrong → take_snapshot() to see actual value
  → If API not called → Check network requests
  → If data not rendering → Check console for errors

Step 4: Fix and retry
  → Modify code/API/data as needed
  → Clear form/reset state if needed
  → Retry interaction
  → Verify with screenshot + console
```

### Phase 5: Direct JavaScript Execution (Last Resort)

When UI interactions cannot be performed through normal means:

```javascript
// Directly manipulate DOM or trigger events
evaluate_script(() => {
  // Example 1: Set form field value directly
  document.querySelector('#email').value = 'test@example.com';
  document.querySelector('#email').dispatchEvent(new Event('change'));

  // Example 2: Click element programmatically
  document.querySelector('.submit-button').click();

  // Example 3: Verify element state
  return document.querySelector('#form').value;
})
```

**Use only when:** Standard interactions fail, timeout errors persist after 100+ seconds, or direct DOM access is necessary for testing.

## Verification Checklist (End of Every Test)

Before claiming a feature is "complete" or "working":

- [ ] **Visual Verification**: Screenshot shows expected UI changes
- [ ] **No JavaScript Errors**: `list_console_messages()` shows no error-type messages
- [ ] **API Calls Correct**: Network tab shows correct endpoints and status 200
- [ ] **Data Rendering**: Form fields/displays show correct values from API
- [ ] **User Flow Complete**: All intended actions completed successfully
- [ ] **Edge Cases Tested**: Try invalid input, empty states, error states
- [ ] **Repeated 2-3 Times**: Interaction works consistently, not intermittent

**If any check fails:** Continue debugging using Phase 4 error handling until all checks pass.

## Troubleshooting Reference

See `references/troubleshooting.md` for detailed solutions to:
- Timeout errors and how to extend wait times
- XPath/HTML element finding techniques
- JavaScript console error investigation
- Network request debugging
- Common browser state issues

## Resources

### references/
- `devtools-mcp-workflow.md` - Detailed DevTools MCP method reference and usage examples
- `troubleshooting.md` - Common issues and solutions specific to UI testing
