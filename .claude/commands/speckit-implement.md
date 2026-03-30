---
description: Implement features with Spec Kit - Execute the plan
---

Use Spec Kit to guide the implementation of your specified features. This uses your constitution, specifications, plan, and tasks to generate implementation guidance.

Execute the following command:
```bash
specify implement
```

Optional parameters:
- `--focus="tests"` - Focus on test implementation first (TDD approach)
- `--focus="implementation"` - Focus on main implementation
- `--focus="documentation"` - Focus on documentation

The implement command will:
1. Reference your project constitution for standards
2. Follow your technical plan
3. Implement tasks in order
4. Generate code aligned with specifications
5. Suggest tests and documentation

**Important**: Always use Container-Use environment when implementing to ensure isolated development and proper version control.
