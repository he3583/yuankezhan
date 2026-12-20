import io
s = io.open("ChatService.java", encoding="utf-8").read()
lines = s.split("\n")
for i in range(40, 60): print(i+1, lines[i])
print("---- cidOf ----")
import re
m = re.search(r"public static String cidOf.*?\n    }\n", s, re.S)
print(m.group(0) if m else "NA")
