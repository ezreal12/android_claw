# DevTools MCP Methods Reference

This document provides detailed reference for all Chrome DevTools MCP methods used in UI testing.

## Page Navigation & Setup

### `new_page(url)` - Open New Page
Creates and opens a new browser tab.
```python
mcp__chrome_devtools__new_page(url="https://localhost")
```
**Use when:** Starting fresh test session or testing in isolation.

### `navigate_page(url, type="url")` - Navigate to URL
Navigate current page to a URL or perform history navigation.
```python
# Navigate to URL
navigate_page(url="https://localhost/", type="url")

# Reload page
navigate_page(type="reload")

# Go back/forward in history
navigate_page(type="back")
navigate_page(type="forward")
```

### `select_page(pageIdx)` - Switch Between Pages
Switch focus to a specific browser tab.
```python
list_pages()  # See all open pages
select_page(pageIdx=0)  # Switch to first page
```

### `close_page(pageIdx)` - Close Page
Close a specific browser tab.
```python
close_page(pageIdx=1)  # Close second page
```

---

## Information Gathering

### `take_snapshot()` - Get HTML Tree
Capture accessibility tree with element UIDs for debugging and element identification.
```python
take_snapshot()
# Returns: Text representation of page elements with UIDs
```
**Output includes:**
- Element hierarchy
- Element UIDs (use for interactions)
- Element types (button, input, div, etc.)
- Text content
- Classes and IDs

**Use when:**
- Need to identify element UIDs before interaction
- Debugging "element not found" errors
- Verifying element visibility and state

### `take_screenshot()` - Visual Verification
Capture screenshot of current page.
```python
take_screenshot()
# Saves PNG image for visual inspection

# Save to specific path
take_screenshot(filePath="/tmp/test_screenshot.png", format="png")

# Different formats
take_screenshot(format="jpeg", quality=85)
take_screenshot(format="webp", quality=90)
```

**Use when:**
- Verify UI renders correctly
- Capture evidence of successful interaction
- Compare visual changes before/after
- Debugging layout or styling issues

### `list_console_messages(types=[], pageSize=20)` - Check for Errors
Get JavaScript console messages (errors, warnings, logs, etc.).
```python
# All messages
list_console_messages()

# Only errors and warnings
list_console_messages(types=["error", "warn"])

# Limit results
list_console_messages(types=["error"], pageSize=10)
```

**Message types:**
- `"error"` - JavaScript errors (CRITICAL - block testing)
- `"warn"` - Warnings (investigate but may not block)
- `"log"` - Console.log() output (informational)
- `"info"` - Info messages
- `"debug"` - Debug messages

**Use when:**
- After every interaction to verify no errors
- When interaction behaves unexpectedly
- To investigate JavaScript runtime issues

### `get_console_message(msgid)` - Get Error Details
Get full details of a specific console message.
```python
messages = list_console_messages(types=["error"])
# Returns messages with IDs

# Get full error details
error_details = get_console_message(msgid=0)
# Returns: Full error stack trace and context
```

### `list_network_requests(resourceTypes=[], pageSize=20)` - Check API Calls
Get all network requests made by the page (API calls, resource loads, etc.).
```python
# All requests
list_network_requests()

# Only API calls (fetch/xhr)
list_network_requests(resourceTypes=["fetch", "xhr"])

# Only image/font loads
list_network_requests(resourceTypes=["image", "font"])
```

**Resource types:**
- `"fetch"` / `"xhr"` - API calls
- `"document"` - Page HTML
- `"script"` - JavaScript files
- `"stylesheet"` - CSS files
- `"image"` / `"font"` - Media files

**Use when:**
- Verify API was called with correct endpoint
- Check API response status (200 = success, 4xx/5xx = error)
- Inspect request headers or response data

### `get_network_request(reqid)` - Get Request Details
Get full details of a specific network request.
```python
requests = list_network_requests(resourceTypes=["fetch"])

# Get details of first API call
request_details = get_network_request(reqid=requests[0]['id'])
# Returns: URL, method, status, headers, request body, response body
```

---

## User Interactions

### `click(uid)` - Click Element
Click a button, link, or interactive element.
```python
# Single click
click(uid="element_uid_123")

# Double click
click(uid="element_uid_456", dblClick=True)
```

**Use when:** Clicking buttons, links, checkboxes, dropdown triggers.

### `fill(uid, value)` - Type in Input
Type text into an input field or select option from dropdown.
```python
# Type text
fill(uid="input_uid_789", value="user@example.com")

# Select dropdown option
fill(uid="select_uid_456", value="Option 1")

# Clear field first if needed - use value=""
fill(uid="input_uid_789", value="")  # Clear
fill(uid="input_uid_789", value="new value")  # Type new value
```

**Use when:** Entering text in forms, selecting from dropdowns.

### `fill_form(elements)` - Fill Multiple Fields
Fill multiple form fields at once.
```python
fill_form(elements=[
  {"uid": "email_field", "value": "test@example.com"},
  {"uid": "password_field", "value": "password123"},
  {"uid": "name_field", "value": "Test User"}
])
```

**Use when:** Filling entire forms with multiple fields.

### `press_key(key)` - Keyboard Input
Press keyboard keys and key combinations.
```python
# Single keys
press_key(key="Enter")
press_key(key="Tab")
press_key(key="Escape")

# Key combinations
press_key(key="Control+A")      # Select all
press_key(key="Control+C")      # Copy
press_key(key="Control+V")      # Paste
press_key(key="Shift+Tab")      # Shift+Tab
press_key(key="Alt+F")          # Alt+F
```

**Common keys:** Enter, Tab, Escape, Backspace, Delete, ArrowUp, ArrowDown, Home, End, PageUp, PageDown

**Use when:** Submitting forms, navigating with keyboard, triggering keyboard shortcuts.

### `hover(uid)` - Hover Over Element
Hover mouse over an element to trigger hover states.
```python
hover(uid="button_uid_123")
```

**Use when:** Testing hover tooltips, dropdown triggers, visual hover states.

### `drag(from_uid, to_uid)` - Drag and Drop
Drag element from one location to another.
```python
drag(from_uid="draggable_item", to_uid="drop_target")
```

**Use when:** Testing drag-and-drop functionality.

### `upload_file(uid, filePath)` - Upload File
Upload a file through file input.
```python
upload_file(uid="file_input_uid", filePath="/path/to/file.pdf")
```

**Use when:** Testing file upload functionality.

---

## Wait & Timing

### `wait_for(text, timeout=5000)` - Wait for Text
Wait for specific text to appear on page.
```python
# Wait for text (default 5 seconds)
wait_for(text="Loading complete", timeout=5000)

# Wait longer
wait_for(text="Data loaded", timeout=30000)

# Maximum timeout (100 seconds)
wait_for(text="Slow operation complete", timeout=100000)
```

**Use when:**
- Waiting for async content to load
- Ensuring dynamic content appears before next interaction
- Handling slow network or processing

---

## Browser Emulation

### `emulate()` - Emulate Device/Network Conditions
Simulate different network speeds or CPU throttling.
```python
# Slow 3G network
emulate(networkConditions="Slow 3G")

# Fast 4G network
emulate(networkConditions="Fast 4G")

# Offline
emulate(networkConditions="Offline")

# Disable emulation
emulate(networkConditions="No emulation")

# CPU throttling (4x slower)
emulate(cpuThrottlingRate=4)

# Geolocation
emulate(geolocation={"latitude": 37.7749, "longitude": -122.4194})
```

**Network options:** "No emulation", "Offline", "Slow 3G", "Fast 3G", "Slow 4G", "Fast 4G"

**Use when:** Testing performance, offline functionality, location-based features.

---

## Advanced: JavaScript Execution

### `evaluate_script(function, args=[])` - Run JavaScript
Execute arbitrary JavaScript in page context.
```python
# Simple query
evaluate_script(function="() => document.title")
# Returns: "Page Title"

# DOM manipulation
evaluate_script(function="""() => {
  document.querySelector('#email').value = 'test@example.com';
  document.querySelector('#email').dispatchEvent(new Event('change'));
  return 'Done';
}""")

# Get element state
evaluate_script(function="""() => {
  return {
    email: document.querySelector('#email').value,
    isValid: document.querySelector('form').checkValidity()
  };
}""")

# Pass arguments
evaluate_script(function="""(selector) => {
  return document.querySelector(selector).textContent;
}""", args=[{"uid": "target_element"}])
```

**Use when:**
- UI interactions fail repeatedly
- Need to directly manipulate DOM
- Verify complex element states
- Trigger custom JavaScript events

---

## Dialog Handling

### `handle_dialog(action="accept", promptText="")` - Handle Dialogs
Handle browser dialogs (alert, confirm, prompt).
```python
# Accept alert or confirm
handle_dialog(action="accept")

# Dismiss confirm or prompt
handle_dialog(action="dismiss")

# Respond to prompt
handle_dialog(action="accept", promptText="user input")
```

**Use when:** Handling alert, confirm, or prompt dialogs.

---

## Resize & Performance

### `resize_page(width, height)` - Resize Browser Window
Change viewport size for responsive design testing.
```python
# Desktop
resize_page(width=1920, height=1080)

# Tablet
resize_page(width=768, height=1024)

# Mobile
resize_page(width=375, height=667)
```

### Performance Tracing

```python
# Start performance trace
performance_start_trace(reload=True, autoStop=True)

# After test completes, automatically stops
# Results include Core Web Vitals (LCP, FID, CLS)

# Or manually stop
performance_stop_trace()

# Analyze specific insight
performance_analyze_insight(insightSetId="set1", insightName="LCPBreakdown")
```

---

## Common Testing Patterns

### Pattern 1: Form Submission
```python
# 1. Capture snapshot to get element UIDs
take_snapshot()

# 2. Fill form fields
fill(uid="email_uid", value="test@example.com")
fill(uid="password_uid", value="password123")

# 3. Submit form
click(uid="submit_button_uid")

# 4. Wait for success message
wait_for(text="Login successful", timeout=5000)

# 5. Verify no errors
list_console_messages(types=["error"])

# 6. Take screenshot evidence
take_screenshot()
```

### Pattern 2: API Data Verification
```python
# 1. Take action that triggers API call
click(uid="fetch_data_button")

# 2. Wait for data to load
wait_for(text="Data loaded", timeout=10000)

# 3. Check API calls
requests = list_network_requests(resourceTypes=["fetch"])
api_response = get_network_request(reqid=requests[0]['id'])
# Verify: status 200, correct endpoint, correct response data

# 4. Verify rendering
take_snapshot()
# Check that data appears in DOM

# 5. Check console for errors
list_console_messages(types=["error"])
```

### Pattern 3: Error State Recovery
```python
# 1. Trigger error condition (invalid input, etc.)
fill(uid="email_field", value="invalid")
click(uid="submit_button")

# 2. Wait for error message
wait_for(text="Invalid email", timeout=5000)

# 3. Take screenshot of error state
take_screenshot()

# 4. Fix and retry
fill(uid="email_field", value="")
fill(uid="email_field", value="valid@example.com")
click(uid="submit_button")

# 5. Verify success
wait_for(text="Success", timeout=5000)
list_console_messages(types=["error"])
```
