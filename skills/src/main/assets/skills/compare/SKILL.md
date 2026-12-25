---
name: compare
description: Compare things with facts from the web and give a recommendation, in the background.
workflow: true
---

# Compare

A workflow: the app does these steps one after the other and shows the result on the Agents page.

1. Search the web for the most important facts of the first thing in: {input}. Write them down with their source.
2. Search the web for the same facts of every other thing in: {input}. Write them down with their source.
3. Make a table from these facts, with one row for each fact and one column for each thing. Leave a cell empty when the fact was not found.
4. Say in three sentences which one suits whom, from the table alone.
