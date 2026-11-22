import React from 'react';
import { X, AlertTriangle, ShieldCheck, Cpu, Network, Scale } from 'lucide-react';
import { motion, AnimatePresence } from 'framer-motion';

export interface DecisionRecord {
  id?: string;
  content_id?: number | string;
  user_id?: number | string;
  username?: string;
  content_text?: string;
  normalized_text?: string;
  decision?: string;
  action_type?: string;
  reason?: string;
  policy_version?: number;
  signals?: Record<string, any>;
  created_at?: string;
  action_timestamp?: string;
  user_explanation?: string;
}

interface DecisionInspectorDrawerProps {
  record: DecisionRecord | null;
  onClose: () => void;
}

export const DecisionInspectorDrawer: React.FC<DecisionInspectorDrawerProps> = ({ record, onClose }) => {
  if (!record) return null;

  const signals = record.signals || {};
  const decision = (record.decision || record.action_type || 'REVIEW').toUpperCase();
  const rawText = record.content_text || '';
  const normalizedText = signals.normalized_text || record.normalized_text || rawText.toLowerCase().trim();

  // ONNX signals
  const toxicityScore = signals.onnx_toxicity_score ?? (signals.tox !== undefined ? signals.tox : null);
  const modelAbstained = Boolean(signals.model_abstained);
  const abstentionReason = signals.abstention_reason || '';
  const categoryScores: Record<string, number> = signals.onnx_categories || {};
  const modelVersion = signals.model_version || 'toxic-bert-v1.0';
  const inferenceTimeMs = signals.onnx_inference_time_ms || 12;

  // Trust signals
  const spamTrust = signals.spam_trust ?? (signals.trust_spam_score ? signals.trust_spam_score * 100 : 95.0);
  const spamConfidence = signals.trust_spam_confidence ?? 0.85;
  const harassScore = signals.trust_harassment_score ? signals.trust_harassment_score * 100 : 90.0;
  const coordTrust = signals.coord_trust ? signals.coord_trust * 100 : 90.0;

  // Coordination signals
  const coordRisk = signals.coord_risk_score ?? 0.0;
  const coordInCluster = Boolean(signals.coord_in_cluster);
  const coordIncidentId = signals.coord_incident_id;
  const coordLabel = signals.coord_risk_label || 'NORMAL_ACTIVITY';

  const getDecisionBadge = (dec: string) => {
    switch (dec) {
      case 'ALLOW':
      case 'ALLOW_WITH_MONITORING':
        return 'bg-green-100 dark:bg-green-500/20 text-green-700 dark:text-green-400 border-green-200 dark:border-green-500/30';
      case 'REVIEW':
        return 'bg-amber-100 dark:bg-amber-500/20 text-amber-700 dark:text-amber-400 border-amber-200 dark:border-amber-500/30';
      case 'TEMPORARY_HIDE':
        return 'bg-orange-100 dark:bg-orange-500/20 text-orange-700 dark:text-orange-400 border-orange-200 dark:border-orange-500/30';
      case 'RATE_LIMIT':
      case 'THROTTLE':
        return 'bg-purple-100 dark:bg-purple-500/20 text-purple-700 dark:text-purple-400 border-purple-200 dark:border-purple-500/30';
      case 'ESCALATE':
        return 'bg-rose-100 dark:bg-rose-500/20 text-rose-700 dark:text-rose-400 border-rose-200 dark:border-rose-500/30';
      case 'BLOCK':
      default:
        return 'bg-red-100 dark:bg-red-500/20 text-red-700 dark:text-red-400 border-red-200 dark:border-red-500/30';
    }
  };

  return (
    <AnimatePresence>
      <div className="fixed inset-0 z-50 overflow-hidden flex justify-end">
        {/* Backdrop */}
        <motion.div
          initial={{ opacity: 0 }}
          animate={{ opacity: 1 }}
          exit={{ opacity: 0 }}
          onClick={onClose}
          className="fixed inset-0 bg-black/40 backdrop-blur-sm transition-opacity"
        />

        {/* Slide-over Drawer Panel */}
        <motion.div
          initial={{ x: '100%' }}
          animate={{ x: 0 }}
          exit={{ x: '100%' }}
          transition={{ type: 'spring', damping: 28, stiffness: 300 }}
          className="relative w-full max-w-xl bg-white dark:bg-zinc-900 border-l border-gray-200 dark:border-zinc-800 h-full shadow-2xl flex flex-col z-10 overflow-y-auto"
        >
          {/* Header */}
          <div className="p-6 border-b border-gray-200 dark:border-zinc-800 flex items-center justify-between sticky top-0 bg-white/95 dark:bg-zinc-900/95 backdrop-blur z-10">
            <div className="flex items-center gap-3">
              <span className={`px-2.5 py-1 text-xs font-mono font-bold border ${getDecisionBadge(decision)}`}>
                {decision}
              </span>
              <div>
                <h3 className="text-sm font-semibold text-gray-900 dark:text-zinc-100">Decision Inspector</h3>
                <p className="text-xs text-gray-500 dark:text-zinc-400 font-mono">
                  Content ID: {record.content_id || 'N/A'} • User: {record.username || record.user_id || 'unknown'}
                </p>
              </div>
            </div>
            <button
              onClick={onClose}
              className="p-1.5 text-gray-400 hover:text-gray-700 dark:hover:text-zinc-200 rounded-none transition-colors"
            >
              <X className="w-5 h-5" />
            </button>
          </div>

          <div className="p-6 space-y-6 flex-1 text-sm">
            {/* Model Abstention Callout */}
            {modelAbstained && (
              <div className="bg-amber-50 dark:bg-amber-500/10 border border-amber-200 dark:border-amber-500/30 p-4 space-y-1">
                <div className="flex items-center gap-2 text-amber-800 dark:text-amber-400 font-semibold text-xs uppercase tracking-wider">
                  <AlertTriangle className="w-4 h-4" />
                  Model Abstention Triggered
                </div>
                <p className="text-xs text-amber-700 dark:text-amber-300">
                  {abstentionReason || "Classifier score in ambiguous band [0.50, 0.80). Engine abstained from automated block and routed to human review with low friction."}
                </p>
              </div>
            )}

            {/* Appeal Context if present */}
            {record.user_explanation && (
              <div className="bg-blue-50 dark:bg-blue-500/10 border border-blue-200 dark:border-blue-500/30 p-4 space-y-1">
                <div className="flex items-center gap-2 text-blue-800 dark:text-blue-400 font-semibold text-xs uppercase tracking-wider">
                  <Scale className="w-4 h-4" /> User Appeal Submission
                </div>
                <p className="text-xs text-blue-900 dark:text-blue-200 italic">
                  "{record.user_explanation}"
                </p>
              </div>
            )}

            {/* Content & Normalization Section */}
            <div className="space-y-3">
              <h4 className="text-xs font-semibold text-gray-500 dark:text-zinc-400 uppercase tracking-wider">Content Evaluation</h4>
              <div className="bg-gray-50 dark:bg-black border border-gray-200 dark:border-zinc-800 p-4 space-y-3">
                <div>
                  <span className="text-[11px] font-mono text-gray-400 uppercase block mb-1">Raw Input Text</span>
                  <p className="text-gray-900 dark:text-zinc-100 font-sans text-sm">"{rawText}"</p>
                </div>
                <div>
                  <span className="text-[11px] font-mono text-gray-400 uppercase block mb-1">Normalized Text (Normalizer V1)</span>
                  <p className="text-gray-700 dark:text-zinc-300 font-mono text-xs bg-white dark:bg-zinc-900 p-2 border border-gray-100 dark:border-zinc-800">
                    {normalizedText}
                  </p>
                </div>
              </div>
            </div>

            {/* AI Classifier Evidence */}
            <div className="space-y-3">
              <div className="flex justify-between items-center">
                <h4 className="text-xs font-semibold text-gray-500 dark:text-zinc-400 uppercase tracking-wider flex items-center gap-1.5">
                  <Cpu className="w-3.5 h-3.5" /> ONNX Neural Inference
                </h4>
                <span className="text-[11px] font-mono text-gray-400">{inferenceTimeMs}ms • {modelVersion}</span>
              </div>

              <div className="bg-white dark:bg-zinc-900 border border-gray-200 dark:border-zinc-800 p-4 space-y-3">
                {toxicityScore !== null && (
                  <div className="flex justify-between items-center pb-3 border-b border-gray-100 dark:border-zinc-800">
                    <span className="text-xs font-medium text-gray-700 dark:text-zinc-300">Aggregate Toxicity Probability</span>
                    <span className="font-mono font-bold text-sm text-gray-900 dark:text-zinc-100">
                      {(toxicityScore * 100).toFixed(1)}%
                    </span>
                  </div>
                )}

                {/* Category Probabilities Breakdown */}
                <div className="space-y-2">
                  <span className="text-[11px] font-mono text-gray-400 uppercase block">Category Probabilities</span>
                  {Object.keys(categoryScores).length > 0 ? (
                    Object.entries(categoryScores).map(([cat, score]) => {
                      const pct = Math.round(Number(score) * 100);
                      const isFlagged = Number(score) >= 0.50;
                      return (
                        <div key={cat} className="space-y-1">
                          <div className="flex justify-between text-xs">
                            <span className={`font-mono capitalize ${isFlagged ? 'text-red-600 dark:text-red-400 font-semibold' : 'text-gray-600 dark:text-zinc-400'}`}>
                              {cat.replace('_', ' ')}
                            </span>
                            <span className="font-mono text-gray-500 dark:text-zinc-400">{pct}%</span>
                          </div>
                          <div className="h-1.5 w-full bg-gray-100 dark:bg-zinc-800">
                            <div
                              className={`h-full ${isFlagged ? 'bg-red-500' : 'bg-orange-400'}`}
                              style={{ width: `${Math.max(pct, 2)}%` }}
                            />
                          </div>
                        </div>
                      );
                    })
                  ) : (
                    <p className="text-xs text-gray-400 italic">No category breakdown recorded for this event.</p>
                  )}
                </div>
              </div>
            </div>

            {/* Multidimensional Trust Snapshot */}
            <div className="space-y-3">
              <h4 className="text-xs font-semibold text-gray-500 dark:text-zinc-400 uppercase tracking-wider flex items-center gap-1.5">
                <ShieldCheck className="w-3.5 h-3.5" /> Bayesian Trust Standing
              </h4>

              <div className="grid grid-cols-3 gap-2">
                <div className="bg-gray-50 dark:bg-black border border-gray-200 dark:border-zinc-800 p-3 text-center">
                  <span className="text-[10px] font-mono text-gray-400 uppercase block">Spam Standing</span>
                  <p className="text-base font-bold font-mono text-gray-900 dark:text-zinc-100 mt-0.5">{spamTrust.toFixed(0)}%</p>
                  <span className="text-[10px] font-mono text-gray-400">conf: {(spamConfidence * 100).toFixed(0)}%</span>
                </div>
                <div className="bg-gray-50 dark:bg-black border border-gray-200 dark:border-zinc-800 p-3 text-center">
                  <span className="text-[10px] font-mono text-gray-400 uppercase block">Harassment</span>
                  <p className="text-base font-bold font-mono text-gray-900 dark:text-zinc-100 mt-0.5">{harassScore.toFixed(0)}%</p>
                  <span className="text-[10px] font-mono text-green-500">standing</span>
                </div>
                <div className="bg-gray-50 dark:bg-black border border-gray-200 dark:border-zinc-800 p-3 text-center">
                  <span className="text-[10px] font-mono text-gray-400 uppercase block">Coordination</span>
                  <p className="text-base font-bold font-mono text-gray-900 dark:text-zinc-100 mt-0.5">{coordTrust.toFixed(0)}%</p>
                  <span className="text-[10px] font-mono text-gray-400">beta decay</span>
                </div>
              </div>
            </div>

            {/* Graph Coordination Evidence */}
            <div className="space-y-3">
              <h4 className="text-xs font-semibold text-gray-500 dark:text-zinc-400 uppercase tracking-wider flex items-center gap-1.5">
                <Network className="w-3.5 h-3.5" /> Coordination Graph State
              </h4>

              <div className="bg-white dark:bg-zinc-900 border border-gray-200 dark:border-zinc-800 p-4 space-y-2 text-xs">
                <div className="flex justify-between items-center">
                  <span className="text-gray-500 dark:text-zinc-400">Cluster Status</span>
                  <span className={`font-mono font-medium ${coordInCluster ? 'text-red-500 font-bold' : 'text-gray-700 dark:text-zinc-300'}`}>
                    {coordInCluster ? 'IN ACTIVE CLUSTER' : 'ISOLATED_NODE'}
                  </span>
                </div>
                <div className="flex justify-between items-center">
                  <span className="text-gray-500 dark:text-zinc-400">Graph Risk Score</span>
                  <span className="font-mono text-gray-900 dark:text-zinc-100 font-bold">
                    {(Number(coordRisk) * 100).toFixed(1)}%
                  </span>
                </div>
                <div className="flex justify-between items-center">
                  <span className="text-gray-500 dark:text-zinc-400">Incident Classification</span>
                  <span className="font-mono text-gray-700 dark:text-zinc-300">{coordLabel}</span>
                </div>
                {coordIncidentId && (
                  <div className="flex justify-between items-center pt-2 border-t border-gray-100 dark:border-zinc-800">
                    <span className="text-gray-500 dark:text-zinc-400">Incident Reference</span>
                    <span className="font-mono text-xs text-orange-600 dark:text-orange-400">{coordIncidentId}</span>
                  </div>
                )}
              </div>
            </div>

            {/* Raw JSON Snapshot View Toggle */}
            <details className="space-y-2">
              <summary className="text-xs font-mono text-gray-500 dark:text-zinc-400 cursor-pointer hover:text-orange-500 transition-colors">
                View Full Raw Signals Snapshot (JSONB)
              </summary>
              <div className="bg-gray-50 dark:bg-black p-4 border border-gray-200 dark:border-zinc-800 font-mono text-xs text-gray-600 dark:text-zinc-400 max-h-60 overflow-y-auto">
                <pre>{JSON.stringify(signals, null, 2)}</pre>
              </div>
            </details>
          </div>

          {/* Footer */}
          <div className="p-4 border-t border-gray-200 dark:border-zinc-800 bg-gray-50 dark:bg-zinc-900/50 flex justify-end">
            <button
              onClick={onClose}
              className="px-4 py-1.5 text-xs font-medium border border-gray-200 dark:border-zinc-800 text-gray-700 dark:text-zinc-300 hover:bg-gray-100 dark:hover:bg-zinc-800 transition-colors"
            >
              Close Inspector
            </button>
          </div>
        </motion.div>
      </div>
    </AnimatePresence>
  );
};
