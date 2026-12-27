import { createRoot } from "react-dom/client";
import "../styles/tokens.css";
import "../styles/base.css";
import "../styles/components.css";
import "../styles/app.css";
import "../styles/proof.css";
import { Verifier } from "./Verifier";

createRoot(document.getElementById("root")!).render(<Verifier />);
